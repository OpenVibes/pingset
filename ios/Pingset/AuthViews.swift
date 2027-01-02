import SwiftUI

struct BrandMark: View {
    var size: CGFloat = 64
    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.23).fill(Color(hex: 0x0E1114))
                .overlay(RoundedRectangle(cornerRadius: size * 0.23).stroke(Color(hex: 0x262E3A), lineWidth: 1.5))
            PMark().fill(C.accent).frame(width: size * 0.5, height: size * 0.55).offset(x: size * 0.02)
        }
        .frame(width: size, height: size)
    }
}

/// The geometric P with its signal dot, from brand/icon.svg (64-unit grid).
struct PMark: Shape {
    func path(in r: CGRect) -> Path {
        let s = min(r.width / 26, r.height / 30)
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: r.minX + (x - 21) * s, y: r.minY + (y - 18) * s) }
        var p = Path()
        p.move(to: pt(21, 48)); p.addLine(to: pt(21, 18)); p.addLine(to: pt(34.5, 18))
        p.addArc(center: pt(34.5, 30), radius: 12 * s, startAngle: .degrees(-90), endAngle: .degrees(90), clockwise: false)
        p.addLine(to: pt(28, 42)); p.addLine(to: pt(28, 48)); p.closeSubpath()
        var hole = Path()
        hole.move(to: pt(28, 25)); hole.addLine(to: pt(34.2, 25))
        hole.addArc(center: pt(34.2, 30), radius: 5 * s, startAngle: .degrees(-90), endAngle: .degrees(90), clockwise: false)
        hole.addLine(to: pt(28, 35)); hole.closeSubpath()
        p = p.subtracting(hole)
        p.addEllipse(in: CGRect(origin: pt(42, 41), size: CGSize(width: 9 * s, height: 9 * s)))
        return p
    }
}

struct ServerSetupView: View {
    @Environment(Store.self) private var store
    @State private var address = ""
    @State private var checking = false
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                BrandMark(size: 72).padding(.top, 60)
                VStack(alignment: .leading, spacing: 6) {
                    Text("Pingset").font(.largeTitle.weight(.bold)).foregroundStyle(C.text)
                    Text("Your private line, hosted at home.").foregroundStyle(C.muted)
                }
                VStack(alignment: .leading, spacing: 8) {
                    Text("Server address").font(.subheadline.weight(.semibold)).foregroundStyle(C.text)
                    TextField("100.64.0.1:8850", text: $address)
                        .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .submitLabel(.go).onSubmit { Task { await connect() } }
                        .field()
                    Text("The address of your Pingset server, for example its Tailscale address and port.")
                        .font(.footnote).foregroundStyle(C.muted)
                }
                if let error { Text(error).font(.footnote).foregroundStyle(C.danger) }
                Button { Task { await connect() } } label: {
                    if checking { ProgressView().tint(C.accentInk) } else { Text("Continue") }
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(address.isEmpty || checking)
            }
            .padding(24)
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
        }
        .onAppear { address = store.server.map { $0.absoluteString.replacingOccurrences(of: "http://", with: "") } ?? "" }
    }

    private func connect() async {
        guard let url = Fmt.normalizeServer(address) else { error = "That doesn't look like an address."; return }
        checking = true; error = nil
        defer { checking = false }
        let api = Api(); api.base = url
        do {
            let h: Health = try await api.call("GET", "/health")
            guard h.app == "pingset" else { error = "That server isn't a Pingset server."; return }
            store.useServer(url)
            store.phase = .login
        } catch {
            self.error = "Couldn't reach \(url.host() ?? address). Check the address and that the VPN is on."
        }
    }
}

struct AuthView: View {
    @Environment(Store.self) private var store
    @State private var status: AuthStatus?
    @State private var sso: SsoButton?
    @State private var register = false
    @State private var email = ""
    @State private var password = ""
    @State private var name = ""
    @State private var invite = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                BrandMark(size: 56).padding(.top, 48)
                VStack(alignment: .leading, spacing: 6) {
                    Text(register ? (status?.hasUsers == false ? "Create the owner account" : "Create account") : "Sign in")
                        .font(.title.weight(.bold)).foregroundStyle(C.text)
                    Text(store.server?.host() ?? "").font(.subheadline).foregroundStyle(C.muted)
                }
                if let sso {
                    Button { Task { await single() } } label: {
                        Label("Continue with \(sso.name ?? "single sign-on")", systemImage: "key")
                            .font(.body.weight(.semibold)).foregroundStyle(C.text)
                            .frame(maxWidth: .infinity).padding(.vertical, 12)
                            .overlay(RoundedRectangle(cornerRadius: 9).stroke(Color(hex: 0x3A4555)))
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain).disabled(busy)
                    Text("or with your email").font(.footnote).foregroundStyle(C.muted).frame(maxWidth: .infinity)
                }
                if status?.hasUsers != false {
                    Picker("", selection: $register) {
                        Text("Sign in").tag(false)
                        Text("Create account").tag(true)
                    }
                    .pickerStyle(.segmented).labelsHidden()
                    .onChange(of: register) { error = nil }
                }
                if register {
                    TextField("Display name", text: $name).textContentType(.name).field()
                }
                TextField("Email", text: $email)
                    .keyboardType(.emailAddress).textContentType(.emailAddress)
                    .textInputAutocapitalization(.never).autocorrectionDisabled().field()
                SecureField("Password", text: $password)
                    .textContentType(register ? .newPassword : .password).field()
                    .onSubmit { Task { await submit() } }
                if register { Text("At least 10 characters.").font(.footnote).foregroundStyle(C.muted) }
                if register && status?.inviteRequired == true {
                    TextField("Invite code", text: $invite).textInputAutocapitalization(.never).autocorrectionDisabled().field()
                }
                if let error { Text(error).font(.footnote).foregroundStyle(C.danger) }
                Button { Task { await submit() } } label: {
                    if busy { ProgressView().tint(C.accentInk) } else { Text(register ? "Create account" : "Sign in") }
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(busy || email.isEmpty || password.count < (register ? 10 : 6) || (register && name.isEmpty))

                if status?.hasUsers != false {
                    Text(register ? "An admin of this server decides what you may use." : "Forgot your password? An admin of this server can set a new one.")
                        .font(.footnote).foregroundStyle(C.muted)
                }
                Button("Use a different server") { store.changeServer() }
                    .font(.subheadline).foregroundStyle(C.muted)
            }
            .padding(24)
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
        }
        .task {
            status = try? await store.api.call("GET", "/auth/status")
            if status?.hasUsers == false { register = true }
            sso = (try? await store.api.call("GET", "/auth/state", as: AuthState.self))?.sso       // older servers don't have it
        }
    }

    private func single() async {
        busy = true; error = nil
        defer { busy = false }
        do { try await store.single() } catch Sso.Trouble.cancelled {} catch { self.error = error.localizedDescription }
    }

    private func submit() async {
        busy = true; error = nil
        defer { busy = false }
        do {
            if register {
                try await store.register(email: email.trimmingCharacters(in: .whitespaces), password: password, name: name, invite: invite)
            } else {
                try await store.signIn(email: email.trimmingCharacters(in: .whitespaces), password: password)
            }
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// Signed in, but chats aren't switched on for this account, or an admin hasn't let it in yet.
struct NothingView: View {
    @Environment(Store.self) private var store
    @State private var busy = false

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            BrandMark(size: 56)
            VStack(alignment: .leading, spacing: 6) {
                Text(store.me?.waiting == true ? "Waiting for an admin" : "Nothing is switched on yet").font(.title.weight(.bold)).foregroundStyle(C.text)
                Text(store.me?.waiting == true ? "Your account is ready. An admin of this server has to let you in first."
                     : "Your account works, but chats aren't switched on for it. Ask an admin of this server.")
                    .foregroundStyle(C.muted)
                Text(store.me?.email ?? "").font(.footnote).foregroundStyle(C.muted).padding(.top, 4)
            }
            Button { Task { busy = true; await store.lookAgain(); busy = false } } label: {
                if busy { ProgressView().tint(C.accentInk) } else { Text("Look again") }
            }
            .buttonStyle(PrimaryButtonStyle()).disabled(busy)
            Button("Sign out") { Task { await store.signOut() } }.font(.subheadline).foregroundStyle(C.muted)
        }
        .padding(24)
        .frame(maxWidth: 480, maxHeight: .infinity)
        .task { while !Task.isCancelled { try? await Task.sleep(for: .seconds(20)); await store.lookAgain() } }
    }
}
