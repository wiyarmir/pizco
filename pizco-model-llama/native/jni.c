// JNI for es.wiyarmir.pizco.model.llama.JniNative. Marshalling only: every generation rule lives
// in pizco_llama.c, and every string crosses as UTF-8 bytes rather than Java's modified UTF-8.
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "pizco_llama.h"

/** Copies a Java byte[] into a NUL-terminated C string. Returns NULL for a NULL array. */
static char *pl_jni_cstring(JNIEnv *env, jbyteArray array) {
  if (array == NULL) return NULL;
  const jsize n = (*env)->GetArrayLength(env, array);
  char *out = (char *)malloc((size_t)n + 1);
  if (out == NULL) return NULL;
  (*env)->GetByteArrayRegion(env, array, 0, n, (jbyte *)out);
  out[n] = '\0';
  return out;
}

JNIEXPORT jlong JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_engineOpen(
    JNIEnv *env, jobject self, jbyteArray model_path, jint n_ctx, jint n_batch, jint n_threads,
    jint n_gpu_layers, jboolean vocab_only) {
  (void)self;
  char *path = pl_jni_cstring(env, model_path);
  if (path == NULL) return PL_E_NATIVE;
  pl_engine_params params;
  params.n_ctx = n_ctx;
  params.n_batch = n_batch;
  params.n_threads = n_threads;
  params.n_gpu_layers = n_gpu_layers;
  params.vocab_only = vocab_only == JNI_TRUE ? 1 : 0;
  pl_engine *engine = NULL;
  const int status = pl_engine_open(path, params, &engine);
  free(path);
  return status == PL_OK ? (jlong)(intptr_t)engine : (jlong)status;
}

JNIEXPORT void JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_engineClose(JNIEnv *env,
                                                                                jobject self,
                                                                                jlong engine) {
  (void)env;
  (void)self;
  pl_engine_close((pl_engine *)(intptr_t)engine);
}

JNIEXPORT jbyteArray JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_render(
    JNIEnv *env, jobject self, jlong engine, jobjectArray roles, jobjectArray contents) {
  (void)self;
  const jsize n = (*env)->GetArrayLength(env, roles);
  if ((*env)->GetArrayLength(env, contents) != n) return NULL;

  char **role_strings = (char **)calloc((size_t)(n > 0 ? n : 1), sizeof(char *));
  char **content_strings = (char **)calloc((size_t)(n > 0 ? n : 1), sizeof(char *));
  if (role_strings == NULL || content_strings == NULL) {
    free(role_strings);
    free(content_strings);
    return NULL;
  }
  int ok = 1;
  for (jsize i = 0; i < n && ok; i++) {
    jbyteArray role = (jbyteArray)(*env)->GetObjectArrayElement(env, roles, i);
    jbyteArray content = (jbyteArray)(*env)->GetObjectArrayElement(env, contents, i);
    role_strings[i] = pl_jni_cstring(env, role);
    content_strings[i] = pl_jni_cstring(env, content);
    ok = role_strings[i] != NULL && content_strings[i] != NULL;
    (*env)->DeleteLocalRef(env, role);
    (*env)->DeleteLocalRef(env, content);
  }

  jbyteArray result = NULL;
  if (ok) {
    int len = 8192;
    char *buf = (char *)malloc((size_t)len);
    if (buf != NULL) {
      int status = pl_render((pl_engine *)(intptr_t)engine, (const char **)role_strings,
                             (const char **)content_strings, (int)n, buf, &len);
      if (status == PL_E_BUFFER_TOO_SMALL) {
        char *grown = (char *)realloc(buf, (size_t)len);
        if (grown != NULL) {
          buf = grown;
          status = pl_render((pl_engine *)(intptr_t)engine, (const char **)role_strings,
                             (const char **)content_strings, (int)n, buf, &len);
        } else {
          status = PL_E_NATIVE;
        }
      }
      if (status == PL_OK) {
        result = (*env)->NewByteArray(env, len);
        if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, len, (const jbyte *)buf);
      }
      free(buf);
    }
  }
  for (jsize i = 0; i < n; i++) {
    free(role_strings[i]);
    free(content_strings[i]);
  }
  free(role_strings);
  free(content_strings);
  return result;
}

JNIEXPORT jlong JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_nowNanos(JNIEnv *env,
                                                                              jobject self) {
  (void)env;
  (void)self;
  return (jlong)pl_now_ns();
}

JNIEXPORT jlong JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_genStart(
    JNIEnv *env, jobject self, jlong engine, jbyteArray prompt, jbyteArray grammar, jint max_tokens,
    jlong deadline_nanos, jfloat temperature, jfloat top_p, jint seed) {
  (void)self;
  char *prompt_string = pl_jni_cstring(env, prompt);
  if (prompt_string == NULL) return PL_E_NATIVE;
  char *grammar_string = pl_jni_cstring(env, grammar);
  if (grammar != NULL && grammar_string == NULL) {
    free(prompt_string);
    return PL_E_NATIVE;
  }
  pl_gen_params params;
  params.prompt = prompt_string;
  params.grammar = grammar_string;
  params.max_tokens = max_tokens;
  params.deadline_ns_monotonic = deadline_nanos;
  params.temperature = temperature;
  params.top_p = top_p;
  params.seed = (uint32_t)seed;
  pl_gen *gen = NULL;
  const int status = pl_gen_start((pl_engine *)(intptr_t)engine, params, &gen);
  free(prompt_string);
  free(grammar_string);
  return status == PL_OK ? (jlong)(intptr_t)gen : (jlong)status;
}

JNIEXPORT jint JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_genStep(JNIEnv *env,
                                                                            jobject self, jlong gen,
                                                                            jbyteArray piece) {
  (void)self;
  const jsize capacity = (*env)->GetArrayLength(env, piece);
  char *buf = (char *)malloc((size_t)(capacity > 0 ? capacity : 1));
  if (buf == NULL) return PL_E_NATIVE;
  int len = (int)capacity;
  const int status = pl_gen_step((pl_gen *)(intptr_t)gen, buf, &len);
  if (status == 1 && len > 0) {
    (*env)->SetByteArrayRegion(env, piece, 0, len, (const jbyte *)buf);
  }
  free(buf);
  // A token whose piece renders as zero bytes is still a token: it must not read as "finished",
  // which would end the loop mid-envelope and report the stop as a clean end of turn.
  if (status == 1) return (jint)len;
  if (status == 0) return (jint)PL_STEP_FINISHED;
  return (jint)status;
}

JNIEXPORT void JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_genCancel(JNIEnv *env,
                                                                              jobject self,
                                                                              jlong gen) {
  (void)env;
  (void)self;
  pl_gen_cancel((pl_gen *)(intptr_t)gen);
}

JNIEXPORT jint JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_genStopReason(JNIEnv *env,
                                                                                  jobject self,
                                                                                  jlong gen) {
  (void)env;
  (void)self;
  return (jint)pl_gen_stop_reason((pl_gen *)(intptr_t)gen);
}

JNIEXPORT jint JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_genPromptTokens(JNIEnv *env,
                                                                                    jobject self,
                                                                                    jlong gen) {
  (void)env;
  (void)self;
  return (jint)pl_gen_prompt_tokens((pl_gen *)(intptr_t)gen);
}

JNIEXPORT void JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_genFree(JNIEnv *env,
                                                                            jobject self,
                                                                            jlong gen) {
  (void)env;
  (void)self;
  pl_gen_free((pl_gen *)(intptr_t)gen);
}

JNIEXPORT jlongArray JNICALL
Java_es_wiyarmir_pizco_model_llama_JniNative_footprint(JNIEnv *env, jobject self) {
  (void)self;
  int64_t current = -1;
  int64_t hwm = -1;
  pl_footprint(&current, &hwm);
  jlongArray result = (*env)->NewLongArray(env, 2);
  if (result == NULL) return NULL;
  jlong values[2];
  values[0] = (jlong)current;
  values[1] = (jlong)hwm;
  (*env)->SetLongArrayRegion(env, result, 0, 2, values);
  return result;
}

JNIEXPORT jint JNICALL Java_es_wiyarmir_pizco_model_llama_JniNative_grammarAccepts(
    JNIEnv *env, jobject self, jlong engine, jbyteArray grammar, jbyteArray candidate) {
  (void)self;
  char *grammar_string = pl_jni_cstring(env, grammar);
  char *candidate_string = pl_jni_cstring(env, candidate);
  jint status = PL_E_NATIVE;
  if (grammar_string != NULL && candidate_string != NULL) {
    int accepted = 0;
    status = (jint)pl_grammar_accepts((pl_engine *)(intptr_t)engine, grammar_string,
                                      candidate_string, &accepted);
  }
  free(grammar_string);
  free(candidate_string);
  return status;
}
