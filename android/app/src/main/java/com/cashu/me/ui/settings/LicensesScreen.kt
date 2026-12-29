package com.cashu.me.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.cashu.me.R
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.theme.CashuTheme

/**
 * Third-party notices.
 *
 * The SIL Open Font License requires the copyright notice and licence text to
 * travel with the font, so bundling Inter and Geist Mono obliges the app to
 * surface theirs. The text is read from `res/raw` rather than `assets` so it is
 * R-referenced and cannot be dropped by resource shrinking without the build
 * failing first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    fun notice(resource: Int) = context.resources.openRawResource(resource)
        .bufferedReader()
        .use { it.readText() }
    val oflInter = remember { notice(R.raw.ofl_inter) }
    val oflGeist = remember { notice(R.raw.ofl_geist) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Licenses", style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        ToolbarIcon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CashuTheme.spacing.comfortable),
        ) {
            FontNotice(
                name = "Inter",
                summary = "Inter sets the text of this wallet. Copyright © 2016 The Inter Project Authors.",
                licence = oflInter,
            )
            FontNotice(
                name = "Geist Mono",
                summary = "Geist Mono sets keys, seed words and tokens. Copyright © 2023 Vercel, Inc.",
                licence = oflGeist,
            )
        }
    }
}

@Composable
private fun FontNotice(name: String, summary: String, licence: String) {
    SectionHeader(name)
    Text(
        text = summary,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = licence,
        // The licence is a legal text, not prose the reader is being
        // invited into: set it small, quiet, and monospaced so it is
        // legible and unmistakably not app copy.
        style = CashuTheme.type.monoCaption,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = CashuTheme.spacing.comfortable),
    )
}
