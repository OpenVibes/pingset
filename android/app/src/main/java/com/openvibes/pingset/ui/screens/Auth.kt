package com.openvibes.pingset.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.openvibes.pingset.data.AuthStatus
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.ServerInfo
import com.openvibes.pingset.ui.PingField
import com.openvibes.pingset.ui.PrimaryButton
import com.openvibes.pingset.ui.ping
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
fun ServerSetupScreen(store: PingsetStore, onConnected: (ServerInfo) -> Unit) {
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun connect() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                onConnected(store.checkServer(address))
            } catch (e: ApiException) {
                error = e.message
            } finally {
                busy = false
            }
        }
    }

    Box(Modifier.fillMaxSize().background(ping.bg).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Brand()
            Spacer(Modifier.height(10.dp))
            Text("Connect to your server", color = ping.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Type the address of the Pingset server you run, for example 100.64.0.1:8850 or https://chat.example.com.",
                color = ping.muted, fontSize = 13.sp,
            )
            PingField(
                address, { address = it; error = null }, "Server address", placeholder = "100.64.0.1:8850",
                keyboard = KeyboardType.Uri, imeAction = ImeAction.Go, onDone = ::connect,
            )
            if (error != null) Text(error!!, color = ping.danger, fontSize = 13.sp)
            PrimaryButton("Continue", Modifier.fillMaxWidth(), enabled = address.isNotBlank(), loading = busy, onClick = ::connect)
            Text(
                "Plain http:// works too — handy over Tailscale.",
                color = ping.muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun AuthScreen(store: PingsetStore, server: String, info: ServerInfo?, onChangeServer: () -> Unit) {
    var status by remember(server) { mutableStateOf<AuthStatus?>(info?.status) }
    var serverError by remember(server) { mutableStateOf<String?>(null) }
    var register by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf(store.lastEmail()) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(server) {
        if (status == null) {
            try {
                status = store.checkServer(server).status
            } catch (e: ApiException) {
                serverError = e.message
            }
        }
    }
    LaunchedEffect(status) {
        // The very first account on a fresh server is created here, so open that tab.
        if (status?.hasUsers == false) register = true
    }

    fun submit() {
        if (busy) return
        error = null
        if (!email.contains('@')) { error = "Enter a valid email address."; return }
        if (password.length < 8 && register) { error = "Use a password of at least 8 characters."; return }
        if (register && name.isBlank()) { error = "What should people call you?"; return }
        busy = true
        scope.launch {
            try {
                if (register) store.register(server, email, password, name, invite.takeIf { status?.inviteRequired == true })
                else store.signIn(server, email, password)
            } catch (e: ApiException) {
                error = e.message
            } finally {
                busy = false
            }
        }
    }

    Box(Modifier.fillMaxSize().background(ping.bg).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Brand()
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(ping.surface).padding(3.dp),
            ) {
                listOf(false to "Sign in", true to "Create account").forEach { (isReg, label) ->
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(7.dp))
                            .background(if (register == isReg) ping.accentSoft else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable { register = isReg; error = null }.padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, color = if (register == isReg) ping.accent else ping.muted, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                }
            }
            if (register) {
                if (status?.hasUsers == false) {
                    Text("This server has no accounts yet. The first account becomes the owner.", color = ping.muted, fontSize = 13.sp)
                } else if (status != null && !status!!.registrationOpen && !status!!.inviteRequired) {
                    Text("Registration looks closed on this server. If it fails, ask the owner for an invite.", color = ping.warning, fontSize = 13.sp)
                }
                PingField(name, { name = it }, "Display name")
            }
            PingField(email, { email = it }, "Email", keyboard = KeyboardType.Email)
            PingField(
                password, { password = it }, "Password", password = !showPassword,
                imeAction = if (register && status?.inviteRequired == true) ImeAction.Next else ImeAction.Go, onDone = ::submit,
                trailing = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Show password", tint = ping.muted)
                    }
                },
            )
            if (register && status?.inviteRequired == true) {
                PingField(invite, { invite = it }, "Invite code", imeAction = ImeAction.Go, onDone = ::submit)
            }
            (error ?: serverError)?.let { Text(it, color = ping.danger, fontSize = 13.sp) }
            PrimaryButton(if (register) "Create account" else "Sign in", Modifier.fillMaxWidth(), enabled = email.isNotBlank() && password.isNotEmpty(), loading = busy, onClick = ::submit)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(server, color = ping.muted, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
                TextButton(onClick = onChangeServer) { Text("Change server", color = ping.accent, fontSize = 13.sp) }
            }
        }
    }
}
