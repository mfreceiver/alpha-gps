package com.sasch.cameragps.sharednew.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import org.jetbrains.compose.resources.StringResource

@Composable
fun SharedBackgroundConditionRow(label: String, value: String, phase: StringResource? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 32.dp)
            .semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = AlphaType.Body,
            color = AlphaTheme.colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        // The value takes only the width it needs: the values here are a few words, and giving
        // them half the row made a long one wrap onto a second line.
        Text(
            text = value,
            style = AlphaType.Label,
            color = AlphaTheme.colors.textPrimary,
            textAlign = TextAlign.End,
            modifier = Modifier.motionReplacement(phase),
        )
    }
}
