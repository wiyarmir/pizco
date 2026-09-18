// Pizco's whole llama.cpp generation, once, behind a C ABI (design §3.1).
//
// Model and context lifecycle, the pinned chat template, tokenisation, the optional grammar
// sampler, the fixed sampler chain, the decode loop and every termination rule live here. The JNI
// binding and the Swift bridge marshal strings and own no generation logic.
//
// Strings crossing this ABI are UTF-8 byte sequences, never Java's modified UTF-8: the bindings
// pass bytes. `pl_gen_step` returns raw piece bytes, which may end mid-character; reassembling
// them into whole code points is the binding's job (R-157).
#ifndef PIZCO_LLAMA_H
#define PIZCO_LLAMA_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Return codes. PL_OK and the positive values are success; everything else is a failure the
// binding maps onto one of LlamaCodes' ModelFailure codes.
#define PL_OK                    0
#define PL_E_NATIVE            (-1)
#define PL_E_BUSY              (-2)
#define PL_E_CONTEXT_OVERFLOW  (-3)
#define PL_E_GRAMMAR           (-4)
#define PL_E_BUFFER_TOO_SMALL  (-5)

// Why a generation stopped, reported by pl_gen_stop_reason once pl_gen_step has returned 0.
// Where the deadline has passed *and* the cancel flag is raised, PL_STOP_DEADLINE is the answer:
// the host raises that flag for its own wall-deadline timer as well as for a cancellation someone
// asked for, so the deadline is what separates the two (R-225).
#define PL_STOP_EOS        0
#define PL_STOP_LENGTH     1
#define PL_STOP_DEADLINE   2
#define PL_STOP_CANCELLED  3

// pl_grammar_accepts: the candidate is not in the grammar's language.
#define PL_GRAMMAR_REJECTED 1

// The JNI binding's encoding for pl_gen_step, which returns a status and a length separately while
// a Java method returns one int: a non-negative result is the number of piece bytes written, which
// may legitimately be 0 for a token that renders as nothing; this is "generation has finished".
// Kept here so both sides name the same number. Distinct from every PL_E_* code.
#define PL_STEP_FINISHED (-100)

typedef struct pl_engine pl_engine;
typedef struct pl_gen pl_gen;

typedef struct {
  int32_t n_ctx;
  int32_t n_batch;      // also n_ubatch; the pinned configuration sets both to the same value
  int32_t n_threads;    // 0 leaves llama.cpp's default
  int32_t n_gpu_layers;
  int32_t vocab_only;   // non-zero: load the vocabulary only and create no context
} pl_engine_params;

/** Loads the model and (unless vocab_only) creates the context. Blocking. */
int pl_engine_open(const char *model_path, pl_engine_params params, pl_engine **out);

/** Frees the context and the model. The caller guarantees no generation is live. */
void pl_engine_close(pl_engine *engine);

/**
 * Renders `n` role/content pairs with the model's own chat template and the assistant generation
 * prefix (llama_chat_apply_template, add_ass = true).
 *
 * `*len` is the capacity of `buf` on entry and the number of bytes written on return. When the
 * rendering does not fit, nothing is written, `*len` becomes the required capacity and the call
 * returns PL_E_BUFFER_TOO_SMALL. The output is not NUL-terminated.
 */
int pl_render(pl_engine *engine, const char **roles, const char **contents, int n, char *buf,
              int *len);

/** This shim's monotonic clock, so a binding can build a deadline in the same epoch. */
int64_t pl_now_ns(void);

typedef struct {
  const char *prompt;                // UTF-8, NUL-terminated
  const char *grammar;               // GBNF, NUL-terminated; NULL in unconstrained mode
  int32_t max_tokens;                // <= 0: whatever the context allows
  int64_t deadline_ns_monotonic;     // 0: no deadline; otherwise pl_now_ns()-based
  float temperature;
  float top_p;
  uint32_t seed;
} pl_gen_params;

/**
 * Admits one generation: tokenises the prompt, refuses a prompt that does not fit in
 * `n_ctx - max_tokens` with PL_E_CONTEXT_OVERFLOW before any decoding, and builds the sampler
 * chain (grammar, top_p, temperature, dist — the pinned order).
 *
 * Returns promptly: prompt batches are decoded by the first pl_gen_step, so a cancel can always
 * reach a live handle. PL_E_BUSY when a generation is already admitted on this engine.
 */
int pl_gen_start(pl_engine *engine, pl_gen_params params, pl_gen **out);

/**
 * Advances one step. Returns 1 with `*piece_len` piece bytes written to `buf`, 0 when generation
 * has finished (ask pl_gen_stop_reason), PL_E_BUFFER_TOO_SMALL with the required capacity in
 * `*piece_len`, or another PL_E_* on a native failure. `*piece_len` is the capacity on entry.
 *
 * The first call also processes the prompt, in batches, polling the cancel flag between them; the
 * abort callback aborts a batch already in flight. Every call polls the deadline and then cancel,
 * in that order (R-225).
 */
int pl_gen_step(pl_gen *gen, char *piece, int *piece_len);

/** Raises the atomic cancel flag. Safe from any thread while the handle is live; idempotent. */
void pl_gen_cancel(pl_gen *gen);

/** PL_STOP_*; meaningful once pl_gen_step has returned 0. */
int pl_gen_stop_reason(pl_gen *gen);

/**
 * How many tokens the rendered prompt tokenised to. Known from pl_gen_start onwards, because the
 * context-overflow refusal is a token count; with the engine's n_ctx it is the context occupancy
 * design §6.4 asks a device record to state. Returns 0 for a NULL handle.
 */
int32_t pl_gen_prompt_tokens(pl_gen *gen);

/** Frees the generation and releases the engine's admission slot. */
void pl_gen_free(pl_gen *gen);

/**
 * Process memory, not engine memory: `rss_current` is VmRSS (Linux/Android) or phys_footprint
 * (Apple); `rss_hwm` is VmHWM or the footprint ledger's peak. Either is -1 where the host does not
 * expose it. Returns PL_OK when at least `rss_current` was read.
 */
int pl_footprint(int64_t *rss_current, int64_t *rss_hwm);

/**
 * Runs `candidate` through llama.cpp's own grammar parser and sampler: PL_OK when the grammar
 * parses and accepts the whole candidate, PL_GRAMMAR_REJECTED when it parses and rejects it,
 * PL_E_GRAMMAR when the GBNF does not parse. `*accepted_tokens` receives how many tokens of the
 * candidate were accepted before the rejection. Test-only; needs a vocabulary, not a context.
 */
int pl_grammar_accepts(pl_engine *engine, const char *grammar, const char *candidate,
                       int *accepted_tokens);

#ifdef __cplusplus
}
#endif

#endif  // PIZCO_LLAMA_H
