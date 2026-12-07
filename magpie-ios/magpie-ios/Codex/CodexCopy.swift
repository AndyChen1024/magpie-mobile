#if os(iOS) && canImport(MagpieShared)
import Foundation
@preconcurrency import MagpieShared

enum CodexCopy {
    static func title(_ title: String) -> String {
        title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? String(localized: "Untitled session") : title
    }

    /// Project labels by `cwd`: the last path component, with one more where two
    /// different paths end the same, so same-named threads stay distinguishable.
    static func projects(_ sessions: [CodexSession]) -> [String: String] {
        let paths = Set(sessions.map(\.cwd))
        func components(_ path: String) -> [String] { path.split(separator: "/").map(String.init) }
        let lastNames = paths.reduce(into: [String: Set<String>]()) { names, path in
            if let last = components(path).last { names[last, default: []].insert(path) }
        }
        return paths.reduce(into: [:]) { labels, path in
            let parts = components(path)
            guard let last = parts.last else { return }
            labels[path] = (lastNames[last]?.count ?? 0) > 1 && parts.count > 1
                ? parts.suffix(2).joined(separator: "/") : last
        }
    }

    static func project(_ cwd: String, in labels: [String: String]) -> String {
        labels[cwd] ?? String(localized: "Project not provided")
    }

    /// Today's times show the hour only. Older ones add the date.
    static func time(_ updatedAt: Int64, now: Date = .now, calendar: Calendar = .current) -> String {
        let date = Date(timeIntervalSince1970: Double(updatedAt))
        return calendar.isDate(date, inSameDayAs: now)
            ? date.formatted(.dateTime.hour().minute())
            : date.formatted(.dateTime.month(.abbreviated).day().hour().minute())
    }

    static func activity(_ entry: CodexEntry) -> String {
        switch entry.activity {
        case "command": String(localized: "Ran \(entry.text)")
        case "fileChange": String(localized: "Changed files")
        default: String(localized: "Used tool \(entry.text)")
        }
    }

    static func turnStatus(_ entry: CodexEntry) -> String {
        let text: String = switch entry.status {
        case "failed": String(localized: "Turn failed. \(entry.text)")
        case "interrupted": String(localized: "Turn interrupted. \(entry.text)")
        default: String(localized: "Turn in progress on your Mac.")
        }
        return text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func sendStatus(_ send: CodexSendState) -> String {
        if send.checking { return String(localized: "Asking your Mac what it received…") }
        let text: String = switch send.phase {
        case .sending: String(localized: "Sending…")
        // Proof of delivery overrules the lost receipt. It is never sent again.
        case .deliveryUnknown where send.delivered || send.inHistory:
            String(localized: "Delivered to your Mac. Waiting for the outcome. It will not be sent again.")
        case .deliveryUnknown: String(localized: "May have run on your Mac. The receipt was lost and the follow-up was not sent again.")
        case .notDelivered: String(localized: "Your Mac confirmed it never received this, so Codex did not run it.")
        case .accepted: String(localized: "Accepted by your Mac. Starting Codex…")
        case .running: String(localized: "Codex is replying…")
        case .completed: String(localized: "Completed. Updating history…")
        case .failed: String(localized: "Ran on your Mac but did not complete. \(error(send.error))")
        case .interrupted: String(localized: "Interrupted. \(error(send.error))")
        case .expired: String(localized: "The 7-day window to check this follow-up has passed. Review the session before sending again.")
        default: ""
        }
        return text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func notice(_ notice: CodexNotice) -> String {
        switch notice.kind {
        case "approval_declined": String(localized: "Declined an approval request: \(notice.text)")
        case "tool_blocked": String(localized: "Stopped at a tool phone sessions do not allow: \(notice.text)")
        case "command": String(localized: "Ran \(notice.text)")
        case "retrying": String(localized: "Retrying. \(notice.text)")
        case "turn_error": String(localized: "Codex reported: \(notice.text)")
        case "output_truncated": String(localized: "The reply is too long to stream. The rest is in the session history.")
        default: notice.text
        }
    }

    static func error(_ code: String?) -> String {
        return switch code {
        case nil, "": ""
        case "no_reply", "cursor_expired": String(localized: "No reply from your Mac. Check the connection and try again.")
        case "codex_disabled": String(localized: "Codex access is turned off on your Mac. Turn it on for Connect Phone on the Mac, then refresh.")
        case "codex_unavailable": String(localized: "Codex was not found on your Mac.")
        case "codex_tools_not_restricted", "policy_not_applied": String(localized: "Your Mac could not confirm the read-only restrictions, so nothing was run.")
        case "invalid_request": String(localized: "This message cannot be sent as written. Edit it and try again.")
        case "request_too_large": String(localized: "This message is too long to send in one piece. Shorten it and try again.")
        case "thread_not_found": String(localized: "This session no longer exists on your Mac.")
        case "thread_busy": String(localized: "This session is busy on your Mac. Wait until it finishes, then send again.")
        case "host_busy": String(localized: "Your Mac is already running other phone follow-ups. Try again shortly.")
        case "operation_limit": String(localized: "Your Mac cannot record more follow-ups right now. Try again later.")
        case "operation_conflict": String(localized: "Your Mac already has a different follow-up under this id. Edit it and send it as a new message.")
        case "unknown_operation": String(localized: "Your Mac no longer has a record of this follow-up. Check the session history.")
        case "storage_failed": String(localized: "Your Mac could not record this follow-up, so nothing was run.")
        case "agent_error", "agent_exited", "operation_failed": String(localized: "Codex on your Mac reported a problem.")
        case "agent_timeout", "timeout": String(localized: "Codex took too long and was stopped.")
        case "not_delivered": String(localized: "Codex never received this message. Nothing was run.")
        case "turn_failed": String(localized: "Codex could not complete this turn.")
        case "tool_blocked": String(localized: "Codex tried to use a tool that phone sessions do not allow, so the turn was stopped.")
        case "host_restarted": String(localized: "The Mac service restarted while Codex was replying.")
        case "delivery_unknown": String(localized: "Your Mac could not tell whether Codex received this message. Check the session before sending it again.")
        case "response_too_large": String(localized: "The reply from your Mac was too large to show.")
        case "device_not_authorized": String(localized: "This phone is no longer authorized on your Mac. Pair again in Connect Phone.")
        case "unsupported_request": String(localized: "The Connect Phone plugin on this Mac does not offer Codex sessions. Update the plugin on the Mac.")
        default: unknownError(code ?? "")
        }
    }

    private static func unknownError(_ code: String) -> String {
        let safeCode = String(code.filter { $0.isLetter || $0.isNumber || $0 == "_" }.prefix(40))
        return String(localized: "Something went wrong (\(safeCode)).")
    }
}
#endif
