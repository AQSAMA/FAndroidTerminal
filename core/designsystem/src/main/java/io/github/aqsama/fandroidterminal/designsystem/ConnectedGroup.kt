// SPDX-License-Identifier: GPL-3.0-only
// Adapted from DenserMeerkat/June, JuneConnectedList.kt and JuneFloatingActionBar.kt.
// Source revision f7501172211624bdfdc2690a8c6794d2483bfafb. See THIRD_PARTY_NOTICES.md.
package io.github.aqsama.fandroidterminal.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Keep a list's focus order local without merging its independent switches and buttons. */
@Composable
fun ConnectedGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier.clip(MaterialTheme.shapes.large).semantics { isTraversalGroup = true },
        verticalArrangement = Arrangement.spacedBy(1.dp),
        content = content,
    )
}
