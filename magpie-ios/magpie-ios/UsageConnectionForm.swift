import SwiftUI
import UniformTypeIdentifiers

struct UsageConnectionForm: View {
    @Environment(\.dismiss) private var dismiss

    @ObservedObject var workspace: UsageWorkspace
    @State private var address = ""
    @State private var key = ""
    @State private var issue: UsageConnectionError?
    @State private var confirmsDisconnect = false
    @State private var importingCertificate = false
    @State private var certificate: GatewayCertificate?
    @State private var keepSavedCertificate = true
    @State private var certificateIssue: String?

    private var hasCertificate: Bool {
        certificate != nil || (keepSavedCertificate && workspace.hasSavedCertificate && (try? UsageOrigin(address)) == workspace.origin)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("https://magpie.local:3425", text: $address)
                        .accessibilityLabel("Gateway address")
                        .accessibilityIdentifier("usage-address")
                        #if os(iOS)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        #endif
                    SecureField(workspace.origin == nil ? String(localized: "Gateway key") : String(localized: "New key (blank keeps current)"), text: $key)
                        .accessibilityLabel("Gateway key")
                        .accessibilityIdentifier("usage-key")
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        #endif
                } header: {
                    Text("Gateway Settings")
                } footer: {
                    Text("Use a Magpie gateway with local network sharing enabled. When you change hosts, enter the key for the new host.")
                }

                if workspace.canConnect {
                    Section {
                        Button { importingCertificate = true } label: {
                            let title = hasCertificate ? String(localized: "Replace CA") : String(localized: "Import CA")
                            Label(title, systemImage: "doc.badge.plus")
                        }
                        .accessibilityIdentifier("usage-import-ca")
                        if hasCertificate {
                            Button("Remove CA", role: .destructive) {
                                certificate = nil
                                keepSavedCertificate = false
                                certificateIssue = nil
                            }
                            .accessibilityIdentifier("usage-remove-ca")
                        }
                        if let certificateIssue {
                            Label(certificateIssue, systemImage: "exclamationmark.circle")
                                .accessibilityIdentifier("usage-ca-issue")
                        }
                    } header: {
                        Text("Gateway CA")
                    } footer: {
                        Text("If your gateway uses a private certificate authority, import its CA file. This certificate applies only to the gateway address above.")
                    }
                }

                if !workspace.canConnect {
                    Section {
                        Label(UsageConnectionError.unavailable.localizedDescription, systemImage: "info.circle")
                    }
                }
                if let issue {
                    Section {
                        Label(issue.localizedDescription, systemImage: "exclamationmark.circle")
                            .accessibilityIdentifier("usage-connection-issue")
                    }
                }
                if workspace.origin != nil || workspace.storageIssue != nil {
                    Section {
                        Button("Disconnect and Remove Connection", role: .destructive) { confirmsDisconnect = true }
                            .accessibilityIdentifier("usage-disconnect")
                    }
                }
            }
            .navigationTitle("Connect to Magpie")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Connect", action: connect)
                        .disabled(!workspace.canConnect || address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("usage-connect-confirm")
                }
            }
        }
        .onAppear { address = workspace.origin?.address ?? "" }
        .fileImporter(isPresented: $importingCertificate, allowedContentTypes: [.data], onCompletion: importCertificate)
        .confirmationDialog("Disconnect and remove this host's gateway key?", isPresented: $confirmsDisconnect, titleVisibility: .visible) {
            Button("Disconnect and Remove", role: .destructive, action: disconnect)
        }
    }

    private func connect() {
        do {
            try workspace.connect(address: address, key: key, certificate: certificate, keepSavedCertificate: keepSavedCertificate)
            key = ""
            dismiss()
        } catch {
            issue = error as? UsageConnectionError ?? .secureStorage
        }
    }

    private func importCertificate(_ result: Result<URL, Error>) {
        do {
            certificate = try GatewayCertificate.read(from: result.get())
            certificateIssue = nil
        } catch let error as GatewayCertificate.ImportError {
            certificateIssue = error.localizedDescription
        } catch {
            certificateIssue = String(localized: "Could not read the CA certificate file.")
        }
    }

    private func disconnect() {
        do {
            try workspace.disconnect()
            key = ""
            dismiss()
        } catch {
            issue = .secureStorage
        }
    }
}
