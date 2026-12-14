package com.aripin.upscaler

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    val vm: MainViewModel = viewModel()
                    // Layar tetap menyala selama proses agar tidak dihentikan sistem.
                    LaunchedEffect(vm.state.busy) {
                        if (vm.state.busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    Screen(vm)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Screen(vm: MainViewModel) {
    val s = vm.state
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> uri?.let(vm::load) }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Upscaler", style = MaterialTheme.typography.headlineMedium)
        Button(
            onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) },
            enabled = !s.busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Pilih gambar / video") }

        val before = s.before
        val after = s.after
        if (before != null && after != null) Compare(before, after)
        else s.preview?.let {
            Text("Asli")
            Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 320.dp), contentScale = ContentScale.Fit)
        }

        val src = s.source
        if (src != null) {
            Text("${if (src.isVideo) "Video" else "Gambar"} asli: ${src.width}×${src.height}")
            Text("Resolusi tujuan", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Target.optionsFor(src).forEach { t ->
                    FilterChip(
                        selected = t == s.target,
                        onClick = { vm.setTarget(t) },
                        enabled = !s.busy && t.blockedReason(src) == null,
                        label = { Text(t.label) },
                    )
                }
            }
            s.target?.let {
                val (w, h) = it.size(src)
                Text("Hasil: $w×$h")
            } ?: Text("Tidak ada resolusi lebih tinggi yang bisa dipakai untuk file ini.")

            if (src.isVideo) {
                Text("Ketajaman: ${(s.sharpness * 100).toInt()}%")
                Slider(value = s.sharpness, onValueChange = vm::setSharpness, enabled = !s.busy)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(s.useAi, { vm.setAi(true) }, { Text("AI (lebih detail)") }, enabled = !s.busy)
                    FilterChip(!s.useAi, { vm.setAi(false) }, { Text("Cepat") }, enabled = !s.busy)
                }
                if (s.useAi && src.width.toLong() * src.height > 2_000_000) {
                    Text("Foto ini besar, mode AI bisa memakan beberapa menit.", color = MaterialTheme.colorScheme.tertiary)
                }
            }

            if (s.busy) {
                LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                Text("${(s.progress * 100).toInt()}%")
                OutlinedButton(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) { Text("Batal") }
            } else {
                Button(onClick = vm::start, enabled = s.target != null, modifier = Modifier.fillMaxWidth()) {
                    Text("Mulai upscale")
                }
            }
        }

        s.message?.let { Text(it) }
        s.result?.let { uri ->
            OutlinedButton(onClick = { open(context, uri) }, modifier = Modifier.fillMaxWidth()) { Text("Buka hasil") }
        }
    }
}

private fun open(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, context.contentResolver.getType(uri))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(intent) }
}
