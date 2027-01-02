package com.openvibes.pingset.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.pingset.R
import com.openvibes.pingset.data.ApiException
import com.openvibes.pingset.data.MIN_PASSWORD
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.ServerInfo
import com.openvibes.pingset.data.missingForSignIn
import com.openvibes.pingset.data.needsInvite
import com.openvibes.pingset.data.noAccessText
import com.openvibes.pingset.data.normalizeServerUrl
import com.openvibes.pingset.data.showsSso
import com.openvibes.pingset.ui.PingField
import com.openvibes.pingset.ui.PrimaryButton
import com.openvibes.pingset.ui.SecondaryButton
import com.openvibes.pingset.ui.ping
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
private fun Brand() {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(84.dp).clip(RoundedCornerShape(22.dp)).background(ping.bg),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(120.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text("Pingset", color = ping.text, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text("Your private line, hosted at home.", color = ping.muted, fontSize = 14.sp)
    }
}

@Composable
fun AuthScreen(store: PingsetStore) {
    var address by rememberSaveable { mutableStateOf(store.serverUrl.value.orEmpty()) }
    var known by remember { mutableStateOf<ServerInfo?>(null) }
    var making by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf(store.lastEmail()) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var invite by rememberSaveable { mutableStateOf("") }
    var hasInvite by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val signingIn by store.signingIn.collectAsState()
    val error by store.signInError.collectAsState()
    val scope = rememberCoroutineScope()
    val working = busy || signingIn
    val asksInvite = making && (hasInvite || needsInvite(known))

    fun say(text: String?) { store.signInError.value = text }

    // Looks at the server once the typing stops. What is wrong with it is only said when somebody presses a button.
    LaunchedEffect(address) {
        if (known?.baseUrl == normalizeServerUrl(address)) return@LaunchedEffect
        known = null
        if (address.isBlank()) return@LaunchedEffect
        delay(600)
        known = try { store.checkServer(address) } catch (_: ApiException) { null }
        // The very first account on a fresh server is created here, so open that side.
        if (known?.status?.hasUsers == false) making = true
    }

    /** Runs [block] with a server that answered as Pingset. */
    fun withServer(block: suspend (ServerInfo) -> Unit) {
        if (working) return
        say(null)
        busy = true
        scope.launch {
            try {
                val server = known?.takeIf { it.baseUrl == normalizeServerUrl(address) } ?: store.checkServer(address).also { known = it }
                block(server)
            } catch (e: ApiException) {
                say(e.message)
            } finally {
                busy = false
            }
        }
    }

    fun single() = withServer { server ->
        if (!showsSso(server)) say("This server has no single sign-on.")
        else if (!store.single(server.baseUrl)) say("This phone has no browser to sign in with.")
    }

    fun submit() {
        missingForSignIn(making, name, email, password)?.let { return say(it) }
        withServer { server ->
            store.rememberServer(server.baseUrl)
            if (making) store.register(server.baseUrl, email, password, name, invite.takeIf { hasInvite || needsInvite(server) })
            else store.signIn(server.baseUrl, email, password)
        }
    }

    Box(Modifier.fillMaxSize().background(ping.bg).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Brand()
            Spacer(Modifier.height(6.dp))
            PingField(address, { address = it; say(null) }, "Server address", placeholder = "100.64.0.1:8850", keyboard = KeyboardType.Uri)
            if (showsSso(known)) {
                SecondaryButton(if (signingIn) "Signing in…" else "Continue with single sign-on", Modifier.fillMaxWidth(), enabled = !working, onClick = ::single)
                Text("or with your email", color = ping.muted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            Segmented(listOf("Sign in", "Create account"), if (making) 1 else 0, { making = it == 1; say(null) })
            if (making) {
                if (known?.status?.hasUsers == false) {
                    Text("This server has no accounts yet. The first account becomes the owner.", color = ping.muted, fontSize = 13.sp)
                } else if (needsInvite(known)) {
                    Text("This server is closed to new accounts. With an invite code you still get in.", color = ping.muted, fontSize = 13.sp)
                }
                PingField(name, { name = it }, "Display name")
            }
            PingField(email, { email = it }, "Email", keyboard = KeyboardType.Email)
            PingField(
                password, { password = it }, if (making) "Password, at least $MIN_PASSWORD characters" else "Password", password = !showPassword,
                imeAction = if (asksInvite) ImeAction.Next else ImeAction.Go, onDone = ::submit,
                trailing = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            if (showPassword) "Hide password" else "Show password", tint = ping.muted,
                        )
                    }
                },
            )
            if (asksInvite) PingField(invite, { invite = it }, "Invite code", imeAction = ImeAction.Go, onDone = ::submit)
            error?.let { Text(it, color = ping.danger, fontSize = 13.sp) }
            PrimaryButton(if (making) "Create account" else "Sign in", Modifier.fillMaxWidth(), enabled = address.isNotBlank() && !signingIn, loading = busy, onClick = ::submit)
            if (making && !asksInvite) TextButton(onClick = { hasInvite = true }, Modifier.align(Alignment.CenterHorizontally)) {
                Text("I have an invite code", color = ping.muted, fontSize = 13.sp)
            }
            Text(
                "Plain http:// works too — handy over Tailscale.",
                color = ping.muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Signed in, but there is nothing to use: an admin hasn't let them in yet, or switched chats off. */
@Composable
fun NoAccessScreen(store: PingsetStore) {
    val me by store.me.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val user = me ?: return
    val (title, text) = noAccessText(user)
    Box(Modifier.fillMaxSize().background(ping.bg).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Brand()
            Spacer(Modifier.height(6.dp))
            Text(title, color = ping.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Text(text, color = ping.muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            PrimaryButton("Look again", Modifier.fillMaxWidth(), loading = busy) {
                busy = true
                scope.launch { store.lookAgain(); busy = false }
            }
            SecondaryButton("Sign out", Modifier.fillMaxWidth(), enabled = !busy) { busy = true; scope.launch { store.signOut(false) } }
            Text("Signed in as ${user.email}", color = ping.muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}
