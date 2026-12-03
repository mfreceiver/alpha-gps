package com.sasch.cameragps.sharednew.ui.help

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.faq_answer_collapsed
import cameragps.sharednew.generated.resources.faq_answer_expanded
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.motion.rememberEnterProgress
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import org.jetbrains.compose.resources.stringResource

@Composable
fun SharedFaqRow(
    question: String,
    subtitle: String?,
    initiallyExpanded: Boolean,
    modifier: Modifier = Modifier,
    answer: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val settled = rememberCompositionSettled()
    val state = stringResource(if (expanded) Res.string.faq_answer_expanded else Res.string.faq_answer_collapsed)

    GlassSurface(
        modifier = modifier.fillMaxWidth().semantics { stateDescription = state },
        onClick = { expanded = !expanded },
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(question, style = AlphaType.Label, color = AlphaTheme.colors.textPrimary)
            if (subtitle != null) {
                Text(subtitle, style = AlphaType.Caption, color = AlphaTheme.colors.textSecondary)
            }
            if (expanded) {
                val progress = rememberEnterProgress(settled)
                // Move the answer's pixels while its links stay at their final hit coordinates.
                Box(
                    Modifier.drawWithContent {
                        translate(top = (1f - progress.value) * MotionTokens.TextShift.toPx()) {
                            this@drawWithContent.drawContent()
                        }
                    }.graphicsLayer { alpha = progress.value },
                ) { answer() }
            }
        }
    }
}
