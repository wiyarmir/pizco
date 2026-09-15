// M3.3 iPhone feasibility spike (spec §1, envelope and grammar per §2.1/§2.3).
//
// One entry point, `Spike.run`, executed once per candidate GGUF in its own test process. It
// answers exactly the questions the model ruling needs and nothing else: what the pinned template
// renders for a five-message conversation including a `tool` role, whether Qwen emits `<think>`
// with and without a closed-thinking assistant prefix, what a grammar-constrained envelope looks
// like, how long a cold load and a decode take, what the process footprint peaks at, and what
// cancellation actually costs during prompt processing and during decoding.
//
// Every number this file prints is labelled with what it includes. Nothing is averaged across
// candidates and nothing is inferred: a measurement that could not be taken is printed as such.
import CryptoKit
import Darwin
import Foundation
import llama

// MARK: - logging

/// Collects the spike transcript. Lines are printed as they happen (so a device run shows progress
/// in the `xcodebuild` output) and appended to a file in the app container, which `run.sh` copies
/// back off the device — the file, not the console, is the artefact.
public final class SpikeLog: @unchecked Sendable {
    private let lock = NSLock()
    private var lines: [String] = []

    public init() {}

    public func line(_ text: String) {
        lock.lock()
        lines.append(text)
        lock.unlock()
        print("SPIKE \(text)")
        fflush(stdout)
    }

    /// A multi-line verbatim block, fenced so the committed log shows exactly what the template
    /// produced, whitespace included.
    public func block(_ title: String, _ text: String) {
        line("\(title): <<<")
        for l in text.split(separator: "\n", omittingEmptySubsequences: false) {
            line("| \(l)")
        }
        line(">>> end \(title) (\(text.utf8.count) bytes)")
    }

    public var text: String {
        lock.lock()
        defer { lock.unlock() }
        return lines.joined(separator: "\n") + "\n"
    }

    public func write(to url: URL) throws {
        try text.write(to: url, atomically: true, encoding: .utf8)
    }
}

// MARK: - process footprint

/// `phys_footprint` from `task_info(TASK_VM_INFO)`: the number iOS jetsam judges, covering the
/// whole process (the test host app, the injected test bundle, and llama.cpp's weights and KV
/// cache), not just llama.cpp.
public func physFootprintBytes() -> UInt64 {
    var info = task_vm_info_data_t()
    var count = mach_msg_type_number_t(
        MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
    let result = withUnsafeMutablePointer(to: &info) {
        $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
            task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
        }
    }
    return result == KERN_SUCCESS ? info.phys_footprint : 0
}

private func mib(_ bytes: UInt64) -> String {
    String(format: "%.1f MiB", Double(bytes) / 1_048_576)
}

/// Samples `phys_footprint` every 500 ms on its own queue and keeps the maximum. The peak is
/// therefore a 500 ms-resolution sample, not a true high-water mark; a spike shorter than the
/// interval can be missed.
private final class FootprintSampler: @unchecked Sendable {
    private let lock = NSLock()
    private var maxBytes: UInt64 = 0
    private var timer: DispatchSourceTimer?

    func start() {
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue(label: "spike.footprint"))
        timer.schedule(deadline: .now(), repeating: .milliseconds(500))
        timer.setEventHandler { [weak self] in self?.sample() }
        timer.resume()
        self.timer = timer
    }

    func sample() {
        let now = physFootprintBytes()
        lock.lock()
        if now > maxBytes { maxBytes = now }
        lock.unlock()
    }

    func stop() -> UInt64 {
        timer?.cancel()
        timer = nil
        lock.lock()
        defer { lock.unlock() }
        return maxBytes
    }
}

// MARK: - cancellation flag

/// Set from another thread to request cancellation. Read both by the generation loop (between
/// tokens) and by llama.cpp's abort callback (inside `llama_decode`). It records the instant it was
/// raised, so the latency measured below starts at the cancelling thread, not at the loop.
private final class CancelFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var raised = false
    private var raisedAt = Double.nan

    var isRaised: Bool {
        lock.lock()
        defer { lock.unlock() }
        return raised
    }

    var raisedAtMs: Double {
        lock.lock()
        defer { lock.unlock() }
        return raisedAt
    }

    func raise() {
        let now = nowMs()
        lock.lock()
        if !raised {
            raised = true
            raisedAt = now
        }
        lock.unlock()
    }

    func lower() {
        lock.lock()
        raised = false
        raisedAt = .nan
        lock.unlock()
    }
}

private let abortCallback: @convention(c) (UnsafeMutableRawPointer?) -> Bool = { data in
    guard let data else { return false }
    return Unmanaged<CancelFlag>.fromOpaque(data).takeUnretainedValue().isRaised
}

private func nowMs() -> Double { Double(DispatchTime.now().uptimeNanoseconds) / 1_000_000 }

// MARK: - the fixed conversation, tool and grammar

/// The one tool the spike hard-codes, in the shape §2.2 renders into the system message.
private let toolSchemaJSON = """
{"type":"object","properties":{"name":{"type":"string"},"quantity":{"type":"integer"}},\
"required":["name","quantity"]}
"""

private let systemMessage = """
You are a shopping list assistant. Reply with exactly one JSON object and nothing else.
Allowed forms:
{"action":"respond","text":"…"}
{"action":"call","tool":"<name>","arguments":{…}}
{"action":"ask_user","question":"…"}
Tools:
add_item — add an item to the shopping list. arguments: \(toolSchemaJSON)
Your own earlier questions appear in the history as respond envelopes.
"""

/// The fixed five-message conversation of the brief: system, user, assistant `call`, `tool` result,
/// user. The `tool` role is the representation §2.2 intends; whether the pinned template renders it
/// is the finding this conversation exists to produce.
private let conversation: [(String, String)] = [
    ("system", systemMessage),
    ("user", "Add two litres of milk to my shopping list."),
    ("assistant", #"{"action":"call","tool":"add_item","arguments":{"name":"milk","quantity":2}}"#),
    ("tool", #"{"tool":"add_item","call_id":"act_1","result":{"ok":true,"id":"item_7"}}"#),
    ("user", "Now add three apples."),
]

/// GBNF for the envelope of §2.1 with the `call` branch specialised to the single `add_item` tool,
/// built the way §2.3 prescribes: declaration order, required members mandatory, no additional
/// properties. `minimum`/`maximum` on `quantity` would be unenforced here too; the spike does not
/// declare any, so there is nothing to list.
private let envelopeGrammar = #"""
root        ::= respond | call | ask
respond     ::= "{\"action\":\"respond\",\"text\":" string "}"
call        ::= "{\"action\":\"call\",\"tool\":\"add_item\",\"arguments\":" add-item "}"
ask         ::= "{\"action\":\"ask_user\",\"question\":" string "}"
add-item    ::= "{\"name\":" string ",\"quantity\":" integer "}"
string      ::= "\"" char* "\""
char        ::= [^"\\\x00-\x1F\x7F] | "\\" (["\\/bfnrt] | "u" hex hex hex hex)
hex         ::= [0-9a-fA-F]
integer     ::= "0" | [1-9] [0-9]*
"""#

// MARK: - the spike

public enum Spike {
    /// Sampling the spike uses everywhere it generates: the values the ruling proposes, so the
    /// numbers below are the numbers the pinned configuration produces.
    public static let temperature: Float = 0.2
    public static let topP: Float = 0.95
    public static let seed: UInt32 = 20_260_915
    public static let contextTokens: UInt32 = 4096
    public static let batchTokens: UInt32 = 512

    public static func run(modelPath: String, label: String, log: SpikeLog) {
        log.line("candidate=\(label)")
        log.line("model-file=\(modelPath)")
        if let size = try? FileManager.default.attributesOfItem(atPath: modelPath)[.size] as? Int64 {
            log.line("model-bytes=\(size)")
        }
        log.line("llama-build=\(String(cString: llama_print_system_info()))")
        log.line("baseline-footprint-before-backend-init=\(mib(physFootprintBytes()))")

        llama_backend_init()
        let sampler = FootprintSampler()
        sampler.start()

        // 1. cold load, in a process that has not loaded a model before (run.sh gives each
        //    candidate its own `xcodebuild test` invocation, so this is a fresh process).
        var modelParams = llama_model_default_params()
        modelParams.n_gpu_layers = 999  // Metal, all layers; the iPhone backend the ruling pins
        let loadStart = nowMs()
        guard let model = llama_model_load_from_file(modelPath, modelParams) else {
            log.line("RESULT=load-failed")
            _ = sampler.stop()
            llama_backend_free()
            return
        }
        let loadMs = nowMs() - loadStart
        log.line("load-ms=\(String(format: "%.0f", loadMs)) (llama_model_load_from_file only, "
            + "Metal n_gpu_layers=999, no context yet)")
        log.line("model-size-in-memory=\(mib(llama_model_size(model))) (llama_model_size: the "
            + "weights as llama.cpp holds them)")
        log.line("footprint-after-model-load=\(mib(physFootprintBytes())) — NOTE: the weights are "
            + "mmapped from the GGUF, and clean file-backed pages are not counted in "
            + "phys_footprint, so this figure and the peak below EXCLUDE most of the "
            + "model-size-in-memory above. Add the two for a host that counts mapped weights.")

        let vocab = llama_model_get_vocab(model)

        // 2. what the pinned template renders.
        renderTemplate(model: model, log: log)

        // 3. a context, then everything that needs one.
        var ctxParams = llama_context_default_params()
        ctxParams.n_ctx = contextTokens
        ctxParams.n_batch = batchTokens
        ctxParams.n_ubatch = batchTokens
        let cancel = CancelFlag()
        ctxParams.abort_callback = abortCallback
        ctxParams.abort_callback_data = Unmanaged.passUnretained(cancel).toOpaque()
        guard let ctx = llama_init_from_model(model, ctxParams) else {
            log.line("RESULT=context-failed")
            llama_model_free(model)
            _ = sampler.stop()
            llama_backend_free()
            return
        }
        log.line("context n_ctx=\(contextTokens) n_batch=\(batchTokens) "
            + "footprint-after-context=\(mib(physFootprintBytes()))")

        let promptDefault = applyTemplate(model: model, messages: conversation, addAssistant: true)
        let promptNoThink = promptDefault + "<think>\n\n</think>\n\n"

        // 4. thinking behaviour, and the perf numbers, from two unconstrained generations.
        thinkingAndPerf(ctx: ctx, vocab: vocab, prompt: promptDefault,
                        which: "default-assistant-prefix", log: log)
        thinkingAndPerf(ctx: ctx, vocab: vocab, prompt: promptNoThink,
                        which: "closed-think-prefix", log: log)

        // 5. the grammar-constrained round trip.
        grammarRoundTrip(ctx: ctx, vocab: vocab, prompt: promptNoThink, log: log)

        // 6. cancellation, both phases.
        cancelDuringPromptProcessing(ctx: ctx, vocab: vocab, flag: cancel, log: log)
        cancelDuringDecoding(ctx: ctx, vocab: vocab, prompt: promptNoThink, flag: cancel, log: log)

        sampler.sample()
        let peak = sampler.stop()
        log.line("peak-footprint=\(mib(peak)) (whole process, sampled every 500 ms, so a shorter "
            + "spike than the interval can be missed)")

        // 7. close, and what the process holds afterwards.
        llama_free(ctx)
        llama_model_free(model)
        log.line("footprint-after-close=\(mib(physFootprintBytes())) "
            + "(after llama_free + llama_model_free, same process)")

        // 8. three load-close cycles, to see whether the footprint after close is stable or grows.
        for cycle in 1...3 {
            var params = llama_model_default_params()
            params.n_gpu_layers = 999
            guard let m = llama_model_load_from_file(modelPath, params) else {
                log.line("cycle-\(cycle)=load-failed")
                continue
            }
            var cp = llama_context_default_params()
            cp.n_ctx = contextTokens
            cp.n_batch = batchTokens
            cp.n_ubatch = batchTokens
            let c = llama_init_from_model(m, cp)
            if let c {
                var tokens = tokenize(vocab: llama_model_get_vocab(m), text: "hello", special: true)
                _ = llama_decode(c, llama_batch_get_one(&tokens, Int32(tokens.count)))
                llama_free(c)
            }
            llama_model_free(m)
            log.line("footprint-after-cycle-\(cycle)=\(mib(physFootprintBytes()))")
        }
        log.line("footprint-after-three-load-close-cycles=\(mib(physFootprintBytes())) "
            + "(each cycle: load, context, one decode, free both)")

        llama_backend_free()
        log.line("RESULT=completed")
    }

    // MARK: template

    private static func renderTemplate(model: OpaquePointer, log: SpikeLog) {
        guard let raw = llama_model_chat_template(model, nil) else {
            log.line("template=absent (llama_model_chat_template returned NULL)")
            return
        }
        let template = String(cString: raw)
        log.line("template-bytes=\(template.utf8.count)")
        log.line("template-sha256=\(sha256Hex(Data(template.utf8)))")
        log.block("template-head", String(template.prefix(400)))

        let withAssistant = applyTemplate(model: model, messages: conversation, addAssistant: true)
        let withoutAssistant = applyTemplate(model: model, messages: conversation,
                                             addAssistant: false)
        log.block("rendered-prompt-add_ass-true", withAssistant)
        let prefix = withAssistant.hasPrefix(withoutAssistant)
            ? String(withAssistant.dropFirst(withoutAssistant.count))
            : "<not a suffix of the add_ass=false rendering>"
        log.block("generation-prefix (add_ass=true minus add_ass=false)", prefix)

        // Did the `tool` role survive, and as what? Print the block around the tool content.
        let toolContent = conversation[3].1
        if let range = withAssistant.range(of: toolContent) {
            let from = withAssistant.index(range.lowerBound, offsetBy: -40,
                                           limitedBy: withAssistant.startIndex)
                ?? withAssistant.startIndex
            log.block("tool-message-rendering (40 bytes of context before the tool content)",
                      String(withAssistant[from..<range.upperBound]))
            log.line("tool-role-rendered=true (the tool content appears in the prompt; the block "
                + "above shows under which role marker)")
        } else {
            log.line("tool-role-rendered=false (the tool message content is absent from the "
                + "rendered prompt)")
        }
    }

    private static func applyTemplate(model: OpaquePointer, messages: [(String, String)],
                                      addAssistant: Bool) -> String {
        let tmpl = llama_model_chat_template(model, nil)
        // Keep every C string alive for the whole call.
        let roles = messages.map { strdup($0.0)! }
        let contents = messages.map { strdup($0.1)! }
        defer {
            roles.forEach { free($0) }
            contents.forEach { free($0) }
        }
        var chat = (0..<messages.count).map {
            llama_chat_message(role: roles[$0], content: contents[$0])
        }
        var size = messages.reduce(0) { $0 + $1.1.utf8.count } * 2 + 4096
        var buf = [CChar](repeating: 0, count: size)
        var written = llama_chat_apply_template(tmpl, &chat, messages.count, addAssistant,
                                                &buf, Int32(size))
        if written > Int32(size) {
            size = Int(written) + 1
            buf = [CChar](repeating: 0, count: size)
            written = llama_chat_apply_template(tmpl, &chat, messages.count, addAssistant,
                                                &buf, Int32(size))
        }
        if written < 0 { return "<llama_chat_apply_template failed: \(written)>" }
        return String(decoding: buf[0..<Int(written)].map { UInt8(bitPattern: $0) }, as: UTF8.self)
    }

    // MARK: generation

    private static func thinkingAndPerf(ctx: OpaquePointer, vocab: OpaquePointer?, prompt: String,
                                        which: String, log: SpikeLog) {
        llama_memory_clear(llama_get_memory(ctx), true)
        let chain = samplerChain(vocab: vocab, grammar: nil)
        defer { llama_sampler_free(chain) }

        var tokens = tokenize(vocab: vocab, text: prompt, special: true)
        log.line("\(which): prompt-tokens=\(tokens.count)")

        let promptStart = nowMs()
        var status: Int32 = 0
        var index = 0
        while index < tokens.count {
            let n = min(Int(batchTokens), tokens.count - index)
            var chunk = Array(tokens[index..<(index + n)])
            status = llama_decode(ctx, llama_batch_get_one(&chunk, Int32(n)))
            if status != 0 { break }
            index += n
        }
        guard status == 0 else {
            log.line("\(which): prompt-decode-failed status=\(status)")
            return
        }
        let promptMs = nowMs() - promptStart

        var text = ""
        var generated = 0
        var firstTokenMs = Double.nan
        var decodeStart = Double.nan
        let budget = 160
        while generated < budget {
            let token = llama_sampler_sample(chain, ctx, -1)
            if generated == 0 {
                firstTokenMs = nowMs() - promptStart
                decodeStart = nowMs()
            }
            if llama_vocab_is_eog(vocab, token) { break }
            text += piece(vocab: vocab, token: token)
            generated += 1
            var next = token
            if llama_decode(ctx, llama_batch_get_one(&next, 1)) != 0 { break }
        }
        let decodeMs = nowMs() - decodeStart
        log.line("\(which): prompt-processing-ms=\(String(format: "%.0f", promptMs)) "
            + "(wall time of the llama_decode calls for \(tokens.count) tokens in batches of "
            + "\(batchTokens); with the Metal backend a decode can complete asynchronously, so "
            + "the first-token figure below is the trustworthy end-to-end number, and the first "
            + "phase of a process also pays Metal warm-up here)")
        log.line("\(which): native-first-token-ms=\(String(format: "%.0f", firstTokenMs)) "
            + "(prompt processing included, measured to the first sampled token)")
        log.line("\(which): decode-tok-per-s="
            + String(format: "%.2f", Double(max(generated - 1, 1)) / (decodeMs / 1000))
            + " (\(generated) tokens after the first, sampling included, budget \(budget))")
        log.line("\(which): think-tag-present=\(text.contains("<think>"))")
        log.block("\(which): generated-text", text)
    }

    private static func grammarRoundTrip(ctx: OpaquePointer, vocab: OpaquePointer?, prompt: String,
                                         log: SpikeLog) {
        llama_memory_clear(llama_get_memory(ctx), true)
        guard let grammar = llama_sampler_init_grammar(vocab, envelopeGrammar, "root") else {
            log.line("grammar: llama_sampler_init_grammar returned NULL — the GBNF did not parse")
            return
        }
        let chain = samplerChain(vocab: vocab, grammar: grammar)
        defer { llama_sampler_free(chain) }
        log.line("grammar: parsed by llama.cpp (llama_sampler_init_grammar root=\"root\")")

        var tokens = tokenize(vocab: vocab, text: prompt, special: true)
        var index = 0
        while index < tokens.count {
            let n = min(Int(batchTokens), tokens.count - index)
            var chunk = Array(tokens[index..<(index + n)])
            if llama_decode(ctx, llama_batch_get_one(&chunk, Int32(n))) != 0 {
                log.line("grammar: prompt decode failed")
                return
            }
            index += n
        }

        var text = ""
        for _ in 0..<256 {
            let token = llama_sampler_sample(chain, ctx, -1)
            if llama_vocab_is_eog(vocab, token) { break }
            text += piece(vocab: vocab, token: token)
            var next = token
            if llama_decode(ctx, llama_batch_get_one(&next, 1)) != 0 { break }
        }
        log.block("grammar: constrained-output", text)
        let object = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any]
        if let object {
            let action = object["action"] as? String ?? "<none>"
            let arguments = object["arguments"].flatMap {
                try? JSONSerialization.data(withJSONObject: $0)
            }
            log.line("grammar: parsed-as-json=true action=\(action) "
                + "tool=\(object["tool"] as? String ?? "<none>") "
                + "arguments=\(arguments.map { String(decoding: $0, as: UTF8.self) } ?? "<none>")")
        } else {
            log.line("grammar: parsed-as-json=false (the constrained output is not one JSON object)")
        }
    }

    // MARK: cancellation

    private static func cancelDuringPromptProcessing(ctx: OpaquePointer, vocab: OpaquePointer?,
                                                     flag: CancelFlag, log: SpikeLog) {
        llama_memory_clear(llama_get_memory(ctx), true)
        let long = String(repeating: "The quick brown fox jumps over the lazy dog. ", count: 300)
        var tokens = tokenize(vocab: vocab, text: long, special: false)
        if tokens.count > Int(contextTokens) - 8 { tokens = Array(tokens[0..<(Int(contextTokens) - 8)]) }
        log.line("cancel-prompt: tokens=\(tokens.count), cancelled 60 ms after the first batch "
            + "starts, batches of \(batchTokens)")

        flag.lower()
        DispatchQueue.global().asyncAfter(deadline: .now() + .milliseconds(60)) { flag.raise() }
        var index = 0
        var status: Int32 = 0
        var batches = 0
        while index < tokens.count {
            if flag.isRaised { break }
            let n = min(Int(batchTokens), tokens.count - index)
            var chunk = Array(tokens[index..<(index + n)])
            status = llama_decode(ctx, llama_batch_get_one(&chunk, Int32(n)))
            batches += 1
            if status != 0 { break }
            index += n
        }
        let stopped = nowMs()
        log.line("cancel-prompt: latency-ms=" + String(format: "%.0f", stopped - flag.raisedAtMs)
            + " (from raising the flag to leaving the prompt loop), batches-run=\(batches), "
            + "tokens-processed=\(index), last-llama_decode-status=\(status) "
            + "(2 means the abort callback aborted the batch itself)")
        // llama.cpp documents the abort callback as CPU-only; on a Metal context it may not fire,
        // in which case the latency above is bounded by one batch and the status is 0.
        flag.lower()
        llama_memory_clear(llama_get_memory(ctx), true)
    }

    private static func cancelDuringDecoding(ctx: OpaquePointer, vocab: OpaquePointer?,
                                             prompt: String, flag: CancelFlag, log: SpikeLog) {
        llama_memory_clear(llama_get_memory(ctx), true)
        let chain = samplerChain(vocab: vocab, grammar: nil)
        defer { llama_sampler_free(chain) }

        var tokens = tokenize(vocab: vocab, text: prompt, special: true)
        var index = 0
        while index < tokens.count {
            let n = min(Int(batchTokens), tokens.count - index)
            var chunk = Array(tokens[index..<(index + n)])
            if llama_decode(ctx, llama_batch_get_one(&chunk, Int32(n))) != 0 { return }
            index += n
        }

        flag.lower()
        var generated = 0
        var reason = "budget-exhausted"
        for _ in 0..<256 {
            let token = llama_sampler_sample(chain, ctx, -1)
            if llama_vocab_is_eog(vocab, token) {
                reason = "end-of-generation before the flag was seen"
                break
            }
            generated += 1
            if generated == 8 { DispatchQueue.global().async { flag.raise() } }
            var next = token
            let status = llama_decode(ctx, llama_batch_get_one(&next, 1))
            if status != 0 {
                reason = status == 2
                    ? "llama_decode aborted by the abort callback (status 2), inside the step"
                    : "llama_decode failed with status \(status)"
                break
            }
            if flag.isRaised {
                reason = "the loop saw the flag between steps"
                break
            }
        }
        let stopped = nowMs()
        log.line("cancel-decode: stop-reason=\(reason) tokens-before-stop=\(generated) "
            + "latency-ms=" + String(format: "%.0f", stopped - flag.raisedAtMs)
            + " (from raising the flag on another thread to leaving the token loop; the loop "
            + "checks the flag once per token, so this is bounded by one decode step)")
        flag.lower()
        llama_memory_clear(llama_get_memory(ctx), true)
    }

    // MARK: helpers

    private static func samplerChain(vocab: OpaquePointer?,
                                     grammar: UnsafeMutablePointer<llama_sampler>?)
        -> UnsafeMutablePointer<llama_sampler>
    {
        let chain = llama_sampler_chain_init(llama_sampler_chain_default_params())!
        if let grammar { llama_sampler_chain_add(chain, grammar) }
        llama_sampler_chain_add(chain, llama_sampler_init_top_p(topP, 1))
        llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature))
        llama_sampler_chain_add(chain, llama_sampler_init_dist(seed))
        return chain
    }

    private static func tokenize(vocab: OpaquePointer?, text: String, special: Bool)
        -> [llama_token]
    {
        let utf8 = Array(text.utf8)
        var tokens = [llama_token](repeating: 0, count: utf8.count + 8)
        let count = llama_tokenize(vocab, text, Int32(utf8.count), &tokens,
                                   Int32(tokens.count), true, special)
        return count < 0 ? [] : Array(tokens[0..<Int(count)])
    }

    private static func piece(vocab: OpaquePointer?, token: llama_token) -> String {
        var buf = [CChar](repeating: 0, count: 256)
        let n = llama_token_to_piece(vocab, token, &buf, Int32(buf.count), 0, true)
        if n <= 0 { return "" }
        return String(decoding: buf[0..<Int(n)].map { UInt8(bitPattern: $0) }, as: UTF8.self)
    }
}

private func sha256Hex(_ data: Data) -> String {
    SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
}
