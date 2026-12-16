// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Keep actions below the empty state within reach in a short landscape pane. */
@Composable
internal fun FeatureEmptyState(icon: Int, title: String, hint: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val inline = maxWidth >= 460.dp * scale
        val small = maxWidth < 310.dp || scale > 1.2f
        val badge: @Composable () -> Unit = {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(painterResource(icon), null, Modifier.padding(if (small) 8.dp else 12.dp).size(24.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        val message: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, Modifier.semantics { heading() },
                    style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
                if (hint.isNotBlank()) Text(hint, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (inline) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) { badge(); message() }
        } else {
            Column(Modifier.padding(if (small) 6.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                badge()
                message()
            }
        }
    }
}
