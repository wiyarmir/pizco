import PizcoSwift
import SwiftUI

//
//  SessionView.swift — the whole app. Every control carries an accessibility identifier, because
//  the XCUITest death cases (design §5) drive this screen from another process and see identifiers
//  and labels, nothing else. The identifiers are spelled exactly as the Android example's test
//  tags, so one script reads both screens.
//

struct SessionView: View {
  @ObservedObject var model: SessionModel
  @State private var prompt: String = ""
  @State private var resolveOpen = false
  @State private var settingsOpen = false

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 8) {
        header
        controls
        confirmation
        recovery
        transcript
        list
        #if DEBUG
          DeathTestNodes(model: model)
        #endif
      }
      .padding()
      .frame(maxWidth: .infinity, alignment: .leading)
    }
    .sheet(isPresented: $settingsOpen) {
      SettingsSheet(onApply: { _ = model.applySettings($0) }, onDismiss: { settingsOpen = false })
    }
  }

  // MARK: - Pieces

  private var header: some View {
    VStack(alignment: .leading, spacing: 4) {
      Text(phaseLabel).accessibilityIdentifier("phase")
      Text(model.phase.kind).accessibilityIdentifier("phase.kind")
      Text(model.lastResultCode ?? "").accessibilityIdentifier("result.code")
      Text(model.lastRefusal ?? "").accessibilityIdentifier("refusal")
      Text("Model: \(model.adapterIdentity)").accessibilityIdentifier("adapter")
    }
  }

  private var controls: some View {
    VStack(alignment: .leading, spacing: 8) {
      TextField("Ask for something", text: $prompt)
        .textFieldStyle(.roundedBorder)
        .autocorrectionDisabled()
        .textInputAutocapitalization(.never)
        .accessibilityIdentifier("prompt")
      HStack {
        Button("Send") { _ = model.send(prompt) }
          .accessibilityIdentifier("send")
        Button("Cancel") { Task { await model.cancel() } }
          .accessibilityIdentifier("cancel")
        Button("Recreate") { _ = model.recreateSession() }
          .accessibilityIdentifier("recreate")
        Button("Settings") { settingsOpen = true }
          .accessibilityIdentifier("settings")
      }
    }
  }

  @ViewBuilder private var confirmation: some View {
    if case .awaitingConfirmation(let text, let actionKey, _, _) = model.phase {
      VStack(alignment: .leading, spacing: 4) {
        Text(text)
        HStack {
          Button("Approve") { _ = model.resume(.approve(actionKey: actionKey)) }
            .accessibilityIdentifier("approve")
          Button("Reject") {
            _ = model.resume(.reject(actionKey: actionKey, reason: "the user said no"))
          }
          .accessibilityIdentifier("reject")
        }
      }
    }
  }

  @ViewBuilder private var recovery: some View {
    if case .recoveryRequired(let actionKey, let toolName, let operationKey) = model.phase {
      VStack(alignment: .leading, spacing: 4) {
        Text(toolName).accessibilityIdentifier("recovery.tool")
        Text(operationKey ?? "").accessibilityIdentifier("recovery.key")
        Button("Resolve \(toolName)") { resolveOpen = true }
          .accessibilityIdentifier("resolve")
        if resolveOpen {
          Text("Did \(toolName) happen? Check the list below before answering.")
          HStack {
            // Resolved from the ledger, not from the button: the entry and the item commit in one
            // document write, so the repository is the evidence and its stored output is the
            // result core never saw (R-133). An absent entry resolves DidNotHappen.
            Button("Ask the ledger") {
              _ = model.recoverFromLedger(actionKey: actionKey, operationKey: operationKey)
              resolveOpen = false
            }
            .accessibilityIdentifier("resolve-succeeded")
            Button("It did not happen") {
              _ = model.recover(
                actionKey: actionKey,
                resolution: .didNotHappen(
                  message: "the user confirmed nothing was committed"))
              resolveOpen = false
            }
            .accessibilityIdentifier("resolve-did-not-happen")
          }
        }
      }
    }
  }

  private var transcript: some View {
    VStack(alignment: .leading, spacing: 4) {
      Text(model.streamedText).accessibilityIdentifier("streamed")
      // The terminal answer or question, drawn only when the streamed transcript does not already
      // hold it (R-149).
      if let answer = displayAnswer(model.streamedText, model.terminalText) {
        Text(answer).accessibilityIdentifier("answer")
      }
    }
  }

  private var list: some View {
    VStack(alignment: .leading, spacing: 4) {
      Text("\(model.items.count)").accessibilityIdentifier("item.count")
      Text("\(model.ledgerCount)").accessibilityIdentifier("ledger.count")
      // Which resolution this app applied, and what it carried. Drawn here rather than in the
      // recovery section because the section is gone by the time there is an answer, and "none"
      // rather than an empty string because an empty `Text` is not an accessibility element.
      Text(model.lastResolutionKind ?? "none").accessibilityIdentifier("recovery.resolution")
      Text(model.lastResolutionOutputJson ?? "none").accessibilityIdentifier("recovery.output")
      Text(model.lastLedgerOutputJson ?? "none").accessibilityIdentifier("ledger.last.output")
      ForEach(model.items.indices, id: \.self) { index in
        let item = model.items[index]
        Text("\(item.quantity) × \(item.name)").accessibilityIdentifier("item-\(item.name)")
      }
    }
  }

  private var phaseLabel: String {
    switch model.phase {
    case .running(let runId): return "Running \(runId ?? "")"
    case .failed(let code, let message): return "Failed \(code): \(message)"
    default: return model.phase.kind
    }
  }
}

/// The terminal message to draw as the answer block, or nil when there is nothing to draw beside
/// the streamed transcript (R-149). A run that streamed its whole answer ends with a terminal text
/// equal to the accumulation, and showing both would print it twice.
func displayAnswer(_ streamed: String, _ terminal: String?) -> String? {
  guard let terminal, !terminal.isEmpty, terminal != streamed else { return nil }
  return terminal
}

/// Adapter kind, model path and the constrained toggle. Nothing is sent to a new model until the
/// user starts a run.
struct SettingsSheet: View {
  let onApply: (AdapterConfiguration) -> Void
  let onDismiss: () -> Void

  @AppStorage("pizco.settings.kind") private var kind = "none"
  @AppStorage("pizco.settings.baseUrl") private var baseUrl = ""
  @AppStorage("pizco.settings.model") private var model = ""
  @AppStorage("pizco.settings.modelPath") private var modelPath = ""
  @AppStorage("pizco.settings.constrained") private var constrained = true

  var body: some View {
    NavigationStack {
      Form {
        Picker("Adapter", selection: $kind) {
          Text("None").tag("none")
          Text("HTTP").tag("http")
          Text("Embedded llama.cpp").tag("llama")
        }
        .accessibilityIdentifier("settings.kind")
        if kind == "http" {
          TextField("Base URL", text: $baseUrl).accessibilityIdentifier("settings.baseUrl")
          TextField("Model", text: $model).accessibilityIdentifier("settings.model")
        }
        if kind == "llama" {
          TextField("Model path", text: $modelPath).accessibilityIdentifier("settings.modelPath")
          Toggle("Constrained", isOn: $constrained)
            .accessibilityIdentifier("settings.constrained")
        }
      }
      .navigationTitle("Settings")
      .toolbar {
        Button("Apply") {
          onApply(configuration)
          onDismiss()
        }
        .accessibilityIdentifier("settings.apply")
      }
    }
  }

  private var configuration: AdapterConfiguration {
    switch kind {
    case "http": return .http(baseUrl: baseUrl, model: model, apiKey: nil)
    case "llama": return .llama(modelPath: modelPath, constrained: constrained)
    default: return .none
    }
  }
}
