#include "pizco_llama.h"

#include <math.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "llama.h"

#include <stdio.h>

#if defined(__APPLE__)
#include <mach/mach.h>
#include <mach/task_info.h>
#endif

#include <pthread.h>

struct pl_engine {
  struct llama_model *model;
  const struct llama_vocab *vocab;
  struct llama_context *ctx;  // NULL when the engine was opened vocab-only
  int32_t n_ctx;
  int32_t n_batch;
  atomic_int admitted;  // 0 or 1: this engine serves one generation at a time
};

struct pl_gen {
  pl_engine *engine;
  struct llama_sampler *chain;
  llama_token *prompt_tokens;
  int32_t n_prompt;
  int32_t prompt_pos;   // prompt tokens already decoded
  int32_t max_tokens;   // 0: bounded only by the context
  int32_t generated;
  int64_t deadline_ns;  // 0: no deadline
  llama_token pending;  // the last sampled token, still to be fed back
  int has_pending;
  int finished;
  int stop_reason;
  atomic_int cancel;
};

// ---------------------------------------------------------------------------- backend init

static pthread_once_t g_backend_once = PTHREAD_ONCE_INIT;

// llama.cpp prints the whole GGUF metadata dump at info level on every load. A host embedding an
// engine wants its own logs, not that; errors and warnings still reach stderr.
static void pl_log(enum ggml_log_level level, const char *text, void *user_data) {
  (void)user_data;
  if (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN) {
    fputs(text, stderr);
  }
}

static void pl_backend_init(void) {
  llama_log_set(pl_log, NULL);
  llama_backend_init();
}

// ---------------------------------------------------------------------------- clock

int64_t pl_now_ns(void) {
  struct timespec ts;
#if defined(CLOCK_MONOTONIC_RAW)
  clock_gettime(CLOCK_MONOTONIC_RAW, &ts);
#else
  clock_gettime(CLOCK_MONOTONIC, &ts);
#endif
  return (int64_t)ts.tv_sec * 1000000000LL + (int64_t)ts.tv_nsec;
}

static int pl_past_deadline(const pl_gen *gen) {
  return gen->deadline_ns != 0 && pl_now_ns() >= gen->deadline_ns;
}

// The callback llama.cpp polls inside llama_decode, so a batch already in flight stops too and a
// cancel is not bounded by a whole batch. Documented as CPU-only: on a Metal context the loop's
// own between-batch polling is what bounds the latency.
static bool pl_abort_callback(void *data) {
  pl_gen *gen = (pl_gen *)data;
  if (gen == NULL) return false;
  return atomic_load(&gen->cancel) != 0 || pl_past_deadline(gen);
}

// ---------------------------------------------------------------------------- engine

int pl_engine_open(const char *model_path, pl_engine_params params, pl_engine **out) {
  if (model_path == NULL || out == NULL) return PL_E_NATIVE;
  *out = NULL;
  pthread_once(&g_backend_once, pl_backend_init);

  struct llama_model_params model_params = llama_model_default_params();
  model_params.vocab_only = params.vocab_only != 0;
  if (!model_params.vocab_only) model_params.n_gpu_layers = params.n_gpu_layers;

  struct llama_model *model = llama_model_load_from_file(model_path, model_params);
  if (model == NULL) return PL_E_NATIVE;

  pl_engine *engine = (pl_engine *)calloc(1, sizeof(pl_engine));
  if (engine == NULL) {
    llama_model_free(model);
    return PL_E_NATIVE;
  }
  engine->model = model;
  engine->vocab = llama_model_get_vocab(model);
  engine->n_ctx = params.n_ctx;
  engine->n_batch = params.n_batch > 0 ? params.n_batch : 512;
  atomic_init(&engine->admitted, 0);

  if (!model_params.vocab_only) {
    struct llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = (uint32_t)params.n_ctx;
    ctx_params.n_batch = (uint32_t)engine->n_batch;
    ctx_params.n_ubatch = (uint32_t)engine->n_batch;
    if (params.n_threads > 0) {
      ctx_params.n_threads = params.n_threads;
      ctx_params.n_threads_batch = params.n_threads;
    }
    engine->ctx = llama_init_from_model(model, ctx_params);
    if (engine->ctx == NULL) {
      llama_model_free(model);
      free(engine);
      return PL_E_NATIVE;
    }
    engine->n_ctx = (int32_t)llama_n_ctx(engine->ctx);
  }

  *out = engine;
  return PL_OK;
}

void pl_engine_close(pl_engine *engine) {
  if (engine == NULL) return;
  if (engine->ctx != NULL) llama_free(engine->ctx);
  llama_model_free(engine->model);
  free(engine);
}

// ---------------------------------------------------------------------------- template

int pl_render(pl_engine *engine, const char **roles, const char **contents, int n, char *buf,
              int *len) {
  if (engine == NULL || roles == NULL || contents == NULL || len == NULL || n < 0) {
    return PL_E_NATIVE;
  }
  const char *tmpl = llama_model_chat_template(engine->model, NULL);
  if (tmpl == NULL) return PL_E_NATIVE;

  struct llama_chat_message *chat =
      (struct llama_chat_message *)calloc((size_t)(n > 0 ? n : 1), sizeof(struct llama_chat_message));
  if (chat == NULL) return PL_E_NATIVE;
  for (int i = 0; i < n; i++) {
    chat[i].role = roles[i];
    chat[i].content = contents[i];
  }

  const int capacity = *len;
  // llama_chat_apply_template reports the required size when the buffer is too small, but it also
  // writes what fits, so ask with a zero-length buffer first and only render once we can hold it.
  int needed = llama_chat_apply_template(tmpl, chat, (size_t)n, true, NULL, 0);
  if (needed < 0) {
    free(chat);
    return PL_E_NATIVE;
  }
  if (needed > capacity) {
    free(chat);
    *len = needed;
    return PL_E_BUFFER_TOO_SMALL;
  }
  int written = llama_chat_apply_template(tmpl, chat, (size_t)n, true, buf, capacity);
  free(chat);
  if (written < 0) return PL_E_NATIVE;
  *len = written;
  return PL_OK;
}

// ---------------------------------------------------------------------------- generation

static void pl_gen_destroy(pl_gen *gen) {
  if (gen->chain != NULL) llama_sampler_free(gen->chain);
  free(gen->prompt_tokens);
  free(gen);
}

int pl_gen_start(pl_engine *engine, pl_gen_params params, pl_gen **out) {
  if (engine == NULL || out == NULL || params.prompt == NULL) return PL_E_NATIVE;
  *out = NULL;
  if (engine->ctx == NULL) return PL_E_NATIVE;  // vocab-only engine: nothing to generate with

  int expected = 0;
  if (!atomic_compare_exchange_strong(&engine->admitted, &expected, 1)) return PL_E_BUSY;

  pl_gen *gen = (pl_gen *)calloc(1, sizeof(pl_gen));
  if (gen == NULL) {
    atomic_store(&engine->admitted, 0);
    return PL_E_NATIVE;
  }
  gen->engine = engine;
  gen->max_tokens = params.max_tokens > 0 ? params.max_tokens : 0;
  gen->deadline_ns = params.deadline_ns_monotonic;
  gen->stop_reason = PL_STOP_EOS;
  atomic_init(&gen->cancel, 0);

  const int32_t prompt_len = (int32_t)strlen(params.prompt);
  int32_t capacity = prompt_len + 16;
  gen->prompt_tokens = (llama_token *)malloc((size_t)capacity * sizeof(llama_token));
  if (gen->prompt_tokens == NULL) {
    pl_gen_destroy(gen);
    atomic_store(&engine->admitted, 0);
    return PL_E_NATIVE;
  }
  int32_t n_prompt = llama_tokenize(engine->vocab, params.prompt, prompt_len, gen->prompt_tokens,
                                    capacity, true, true);
  if (n_prompt < 0) {
    capacity = -n_prompt;
    llama_token *grown = (llama_token *)realloc(gen->prompt_tokens, (size_t)capacity * sizeof(llama_token));
    if (grown == NULL) {
      pl_gen_destroy(gen);
      atomic_store(&engine->admitted, 0);
      return PL_E_NATIVE;
    }
    gen->prompt_tokens = grown;
    n_prompt = llama_tokenize(engine->vocab, params.prompt, prompt_len, gen->prompt_tokens, capacity,
                              true, true);
  }
  if (n_prompt <= 0) {
    pl_gen_destroy(gen);
    atomic_store(&engine->admitted, 0);
    return PL_E_NATIVE;
  }
  gen->n_prompt = n_prompt;

  // Context overflow, before any decoding: no silent truncation (design §3.1).
  const int32_t reserved = gen->max_tokens > 0 ? gen->max_tokens : 1;
  if (n_prompt > engine->n_ctx - reserved) {
    pl_gen_destroy(gen);
    atomic_store(&engine->admitted, 0);
    return PL_E_CONTEXT_OVERFLOW;
  }

  struct llama_sampler *grammar = NULL;
  if (params.grammar != NULL) {
    grammar = llama_sampler_init_grammar(engine->vocab, params.grammar, "root");
    if (grammar == NULL) {
      pl_gen_destroy(gen);
      atomic_store(&engine->admitted, 0);
      return PL_E_GRAMMAR;
    }
  }
  // The pinned chain, in order: grammar, top_p, temperature, dist (R-150).
  gen->chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
  if (gen->chain == NULL) {
    if (grammar != NULL) llama_sampler_free(grammar);
    pl_gen_destroy(gen);
    atomic_store(&engine->admitted, 0);
    return PL_E_NATIVE;
  }
  if (grammar != NULL) llama_sampler_chain_add(gen->chain, grammar);
  llama_sampler_chain_add(gen->chain, llama_sampler_init_top_p(params.top_p, 1));
  llama_sampler_chain_add(gen->chain, llama_sampler_init_temp(params.temperature));
  llama_sampler_chain_add(gen->chain, llama_sampler_init_dist(params.seed));

  llama_memory_clear(llama_get_memory(engine->ctx), true);
  llama_set_abort_callback(engine->ctx, pl_abort_callback, gen);

  *out = gen;
  return PL_OK;
}

static int pl_stop(pl_gen *gen, int reason) {
  gen->finished = 1;
  gen->stop_reason = reason;
  return 0;
}

/** Decodes the prompt in batches, polling the deadline and then cancel between them (R-225). */
static int pl_process_prompt(pl_gen *gen) {
  pl_engine *engine = gen->engine;
  while (gen->prompt_pos < gen->n_prompt) {
    if (pl_past_deadline(gen)) return pl_stop(gen, PL_STOP_DEADLINE);
    if (atomic_load(&gen->cancel) != 0) return pl_stop(gen, PL_STOP_CANCELLED);
    int32_t n = gen->n_prompt - gen->prompt_pos;
    if (n > engine->n_batch) n = engine->n_batch;
    struct llama_batch batch = llama_batch_get_one(gen->prompt_tokens + gen->prompt_pos, n);
    const int status = llama_decode(engine->ctx, batch);
    if (status != 0) {
      // 2 is "aborted by the abort callback": the flag it read says which of the two it was,
      // and where both hold the deadline is the one that decides (R-225).
      if (pl_past_deadline(gen)) return pl_stop(gen, PL_STOP_DEADLINE);
      if (atomic_load(&gen->cancel) != 0) return pl_stop(gen, PL_STOP_CANCELLED);
      return PL_E_NATIVE;
    }
    gen->prompt_pos += n;
  }
  return 1;
}

int pl_gen_step(pl_gen *gen, char *piece, int *piece_len) {
  if (gen == NULL || piece_len == NULL) return PL_E_NATIVE;
  const int capacity = *piece_len;
  *piece_len = 0;
  if (gen->finished) return 0;

  // The deadline is tested first, and this order is the contract (R-225). The host raises the
  // cancel flag for a cancellation it was asked for *and* for one its own wall-deadline timer
  // produced, so a cancel-first test reported PL_STOP_CANCELLED for every budget exhaustion and
  // the two became indistinguishable to every reader of the statistics.
  if (pl_past_deadline(gen)) return pl_stop(gen, PL_STOP_DEADLINE);
  if (atomic_load(&gen->cancel) != 0) return pl_stop(gen, PL_STOP_CANCELLED);

  pl_engine *engine = gen->engine;

  if (gen->prompt_pos < gen->n_prompt) {
    const int prompt = pl_process_prompt(gen);
    if (prompt != 1) return prompt;
  } else if (gen->has_pending) {
    llama_token next = gen->pending;
    gen->has_pending = 0;
    if (llama_decode(engine->ctx, llama_batch_get_one(&next, 1)) != 0) {
      if (pl_past_deadline(gen)) return pl_stop(gen, PL_STOP_DEADLINE);
      if (atomic_load(&gen->cancel) != 0) return pl_stop(gen, PL_STOP_CANCELLED);
      return PL_E_NATIVE;
    }
  }

  if (gen->max_tokens > 0 && gen->generated >= gen->max_tokens) return pl_stop(gen, PL_STOP_LENGTH);
  if (gen->n_prompt + gen->generated >= engine->n_ctx) return pl_stop(gen, PL_STOP_LENGTH);

  const llama_token token = llama_sampler_sample(gen->chain, engine->ctx, -1);
  if (llama_vocab_is_eog(engine->vocab, token)) return pl_stop(gen, PL_STOP_EOS);

  char buf[512];
  const int n = llama_token_to_piece(engine->vocab, token, buf, (int32_t)sizeof(buf), 0, false);
  if (n < 0) return PL_E_NATIVE;
  if (n > capacity) {
    *piece_len = n;
    return PL_E_BUFFER_TOO_SMALL;
  }
  if (n > 0) memcpy(piece, buf, (size_t)n);
  *piece_len = n;

  gen->generated++;
  gen->pending = token;
  gen->has_pending = 1;
  return 1;
}

void pl_gen_cancel(pl_gen *gen) {
  if (gen == NULL) return;
  atomic_store(&gen->cancel, 1);
}

int pl_gen_stop_reason(pl_gen *gen) { return gen == NULL ? PL_STOP_EOS : gen->stop_reason; }

int32_t pl_gen_prompt_tokens(pl_gen *gen) { return gen == NULL ? 0 : gen->n_prompt; }

void pl_gen_free(pl_gen *gen) {
  if (gen == NULL) return;
  pl_engine *engine = gen->engine;
  if (engine != NULL && engine->ctx != NULL) {
    llama_set_abort_callback(engine->ctx, NULL, NULL);
  }
  pl_gen_destroy(gen);
  if (engine != NULL) atomic_store(&engine->admitted, 0);
}

// ---------------------------------------------------------------------------- footprint

int pl_footprint(int64_t *rss_current, int64_t *rss_hwm) {
  if (rss_current != NULL) *rss_current = -1;
  if (rss_hwm != NULL) *rss_hwm = -1;
#if defined(__APPLE__)
  task_vm_info_data_t info;
  mach_msg_type_number_t count = TASK_VM_INFO_COUNT;
  if (task_info(mach_task_self(), TASK_VM_INFO, (task_info_t)&info, &count) != KERN_SUCCESS) {
    return PL_E_NATIVE;
  }
  if (rss_current != NULL) *rss_current = (int64_t)info.phys_footprint;
  // ledger_phys_footprint_peak only exists in the later revisions of the struct.
  const mach_msg_type_number_t peak_count =
      (mach_msg_type_number_t)((offsetof(task_vm_info_data_t, ledger_phys_footprint_peak) +
                                sizeof(info.ledger_phys_footprint_peak)) /
                               sizeof(natural_t));
  if (rss_hwm != NULL && count >= peak_count) {
    *rss_hwm = (int64_t)info.ledger_phys_footprint_peak;
  }
  return PL_OK;
#else
  FILE *status = fopen("/proc/self/status", "r");
  if (status == NULL) return PL_E_NATIVE;
  char line[256];
  int found_current = 0;
  while (fgets(line, sizeof(line), status) != NULL) {
    long long kb = 0;
    if (rss_current != NULL && sscanf(line, "VmRSS: %lld kB", &kb) == 1) {
      *rss_current = (int64_t)kb * 1024;
      found_current = 1;
    } else if (rss_hwm != NULL && sscanf(line, "VmHWM: %lld kB", &kb) == 1) {
      *rss_hwm = (int64_t)kb * 1024;
    }
  }
  fclose(status);
  return found_current ? PL_OK : PL_E_NATIVE;
#endif
}

// ---------------------------------------------------------------------------- grammar check

int pl_grammar_accepts(pl_engine *engine, const char *grammar_str, const char *candidate,
                       int *accepted_tokens) {
  if (accepted_tokens != NULL) *accepted_tokens = 0;
  if (engine == NULL || grammar_str == NULL || candidate == NULL) return PL_E_NATIVE;

  struct llama_sampler *grammar = llama_sampler_init_grammar(engine->vocab, grammar_str, "root");
  if (grammar == NULL) return PL_E_GRAMMAR;

  const int32_t candidate_len = (int32_t)strlen(candidate);
  int32_t capacity = candidate_len + 16;
  llama_token *tokens = (llama_token *)malloc((size_t)capacity * sizeof(llama_token));
  if (tokens == NULL) {
    llama_sampler_free(grammar);
    return PL_E_NATIVE;
  }
  // parse_special = false: a candidate is model output text, not a template with control tokens.
  int32_t n = llama_tokenize(engine->vocab, candidate, candidate_len, tokens, capacity, false, false);
  if (n < 0) {
    capacity = -n;
    llama_token *grown = (llama_token *)realloc(tokens, (size_t)capacity * sizeof(llama_token));
    if (grown == NULL) {
      free(tokens);
      llama_sampler_free(grammar);
      return PL_E_NATIVE;
    }
    tokens = grown;
    n = llama_tokenize(engine->vocab, candidate, candidate_len, tokens, capacity, false, false);
  }
  if (n < 0) {
    free(tokens);
    llama_sampler_free(grammar);
    return PL_E_NATIVE;
  }

  const int32_t n_vocab = llama_vocab_n_tokens(engine->vocab);
  llama_token_data *cur = (llama_token_data *)malloc((size_t)n_vocab * sizeof(llama_token_data));
  if (cur == NULL) {
    free(tokens);
    llama_sampler_free(grammar);
    return PL_E_NATIVE;
  }

  int result = PL_OK;
  for (int32_t i = 0; i < n; i++) {
    // The grammar sampler masks every token its stacks forbid with -INFINITY; a flat candidate
    // array therefore says exactly which tokens the grammar would allow at this position.
    for (int32_t t = 0; t < n_vocab; t++) {
      cur[t].id = t;
      cur[t].logit = 0.0f;
      cur[t].p = 0.0f;
    }
    llama_token_data_array array = {cur, (size_t)n_vocab, -1, false};
    llama_sampler_apply(grammar, &array);
    if (!isfinite(cur[tokens[i]].logit)) {
      result = PL_GRAMMAR_REJECTED;
      break;
    }
    llama_sampler_accept(grammar, tokens[i]);
    if (accepted_tokens != NULL) *accepted_tokens = (int)(i + 1);
  }

  free(cur);
  free(tokens);
  llama_sampler_free(grammar);
  return result;
}
