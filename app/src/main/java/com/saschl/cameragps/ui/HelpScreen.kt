package com.saschl.cameragps.ui

import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.faq_subtitle_documentation
import cameragps.sharednew.generated.resources.faq_subtitle_privacy
import cameragps.sharednew.generated.resources.faq_subtitle_service
import cameragps.sharednew.generated.resources.faq_subtitle_connect
import cameragps.sharednew.generated.resources.faq_subtitle_appearing
import cameragps.sharednew.generated.resources.faq_subtitle_connecting
import cameragps.sharednew.generated.resources.faq_subtitle_permissions
import cameragps.sharednew.generated.resources.faq_subtitle_accuracy
import cameragps.sharednew.generated.resources.faq_subtitle_background
import cameragps.sharednew.generated.resources.faq_subtitle_disconnects
import cameragps.sharednew.generated.resources.faq_background_work_answer
import cameragps.sharednew.generated.resources.faq_background_work_question
import cameragps.sharednew.generated.resources.faq_camera_not_appearing_answer
import cameragps.sharednew.generated.resources.faq_camera_not_appearing_question
import cameragps.sharednew.generated.resources.faq_camera_not_connecting_answer
import cameragps.sharednew.generated.resources.faq_camera_not_connecting_question
import cameragps.sharednew.generated.resources.faq_connect_camera_answer
import cameragps.sharednew.generated.resources.faq_connect_camera_question
import cameragps.sharednew.generated.resources.faq_disconnects_answer
import cameragps.sharednew.generated.resources.faq_disconnects_question
import cameragps.sharednew.generated.resources.faq_enable_service_answer
import cameragps.sharednew.generated.resources.faq_enable_service_question
import cameragps.sharednew.generated.resources.faq_gps_accuracy_answer
import cameragps.sharednew.generated.resources.faq_gps_accuracy_question
import cameragps.sharednew.generated.resources.faq_permissions_answer
import cameragps.sharednew.generated.resources.faq_permissions_question
import cameragps.sharednew.generated.resources.guide_intro
import cameragps.sharednew.generated.resources.guide_title
import cameragps.sharednew.generated.resources.help_about_title
import cameragps.sharednew.generated.resources.help_faq_title
import cameragps.sharednew.generated.resources.help_need_more_description
import cameragps.sharednew.generated.resources.help_need_more_title
import cameragps.sharednew.generated.resources.help_report_issue
import cameragps.sharednew.generated.resources.how_about_privacy
import cameragps.sharednew.generated.resources.how_about_privacy_answer
import cameragps.sharednew.generated.resources.is_there_documenation
import cameragps.sharednew.generated.resources.is_there_documenation_answer
import cameragps.sharednew.generated.resources.m9_help_about_entry_desc
import com.sasch.cameragps.sharednew.ui.components.ScrollbarLazyColumn
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionSpec
import com.sasch.cameragps.sharednew.ui.components.motion.TransitionRecipe
import com.sasch.cameragps.sharednew.ui.components.motion.FallbackMotion
import com.sasch.cameragps.sharednew.ui.components.page.GlassPageScaffold
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPause
import com.sasch.cameragps.sharednew.ui.help.AlphaGpsLinks
import com.sasch.cameragps.sharednew.ui.help.SharedFaqRow
import com.sasch.cameragps.sharednew.ui.help.rememberOpenExternalLink
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsNavRow
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.saschl.cameragps.ui.about.AboutScreen
import com.saschl.cameragps.ui.about.LicenseTextScreen
import com.saschl.cameragps.ui.about.LicensesScreen
import com.saschl.cameragps.ui.about.PrivacyScreen
import com.saschl.cameragps.ui.nav.AlphaNavDisplay
import com.saschl.cameragps.ui.nav.captureNavigationTitleOnBack
import com.saschl.cameragps.ui.nav.flight
import com.saschl.cameragps.ui.nav.helpEdgeSpec
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private data class FaqItem(
    val questionRes: StringResource,
    val answerRes: StringResource,
    val subtitleRes: StringResource? = null,
    val containsLink: Boolean = false
)

/**
 * Help (FAQ) page. About / open-source licenses / privacy are sub-pages of the help flow (the About
 * entry is the first card), so the app-level navigation keeps a single Help destination.
 */
@Composable
fun HelpScreen(
    onBackClick: () -> Unit,
    onTroubleshootingClick: (() -> Unit)? = null,
    troubleshootingTransition: TransitionSpec? = null,
) {
    // Reading pages pause the backdrop; the short About page keeps it moving.
    val backStack = rememberNavBackStack(HelpDestination.Faq)

    val sceneHost = LocalSceneTransitionHost.current

    fun navigateBack() {
        if (backStack.lastIndex > 0) {
            helpEdgeSpec(backStack.last(), backStack[backStack.lastIndex - 1]).flight?.let {
                sceneHost?.captureNavigationTitleOnBack(it.key, it.fallback)
            }
            backStack.removeAt(backStack.lastIndex)
        } else {
            onBackClick()
        }
    }

    val aboutFlight = checkNotNull(helpEdgeSpec(HelpDestination.Faq, HelpDestination.About).flight)
    val guideFlight = checkNotNull(helpEdgeSpec(HelpDestination.Faq, HelpDestination.Troubleshooting).flight)

    // The stack is typed by NavKey, so the compiler cannot prove the `when` exhaustive. A key
    // outside the hierarchy above is a programming or restore error: it fails with its type
    // instead of opening a blank page.
    AlphaNavDisplay(
        backStack = backStack,
        onBack = { navigateBack() },
        edgeSpec = ::helpEdgeSpec,
    ) { destination ->
        when (destination) {
            HelpDestination.Faq -> NavEntry(destination) {
                BackdropPause("help")
                HelpFaqScreen(
                    onBackClick = { navigateBack() },
                    onAboutClick = {
                        if (backStack.last() != HelpDestination.About) backStack.add(HelpDestination.About)
                    },
                    onTroubleshootingClick = onTroubleshootingClick ?: {
                        if (backStack.last() == HelpDestination.Faq) backStack.add(HelpDestination.Troubleshooting)
                    },
                    troubleshootingFlight = if (onTroubleshootingClick == null) guideFlight
                        else troubleshootingTransition?.flight,
                    aboutFlight = aboutFlight,
                )
            }

            HelpDestination.About -> NavEntry(destination) {
                AboutScreen(
                    onBackClick = { navigateBack() },
                    sceneKey = aboutFlight.key,
                    onOpenGplText = {
                        if (backStack.last() != HelpDestination.GplText) backStack.add(HelpDestination.GplText)
                    },
                    onOpenLicenses = {
                        if (backStack.last() != HelpDestination.Licenses) backStack.add(HelpDestination.Licenses)
                    },
                    onOpenPrivacy = {
                        if (backStack.last() != HelpDestination.Privacy) backStack.add(HelpDestination.Privacy)
                    },
                )
            }

            HelpDestination.Troubleshooting -> NavEntry(destination) {
                TroubleshootingScreen(onBackClick = { navigateBack() }, sceneKey = guideFlight.key)
            }

            HelpDestination.Licenses -> NavEntry(destination) {
                BackdropPause("help")
                LicensesScreen(
                    onBackClick = { navigateBack() },
                    onOpenLicense = { id ->
                        if (backStack.last() != HelpDestination.LicenseText(id)) {
                            backStack.add(HelpDestination.LicenseText(id))
                        }
                    },
                )
            }

            is HelpDestination.LicenseText -> NavEntry(destination) {
                BackdropPause("help")
                LicenseTextScreen(licenseId = destination.id, onBackClick = { navigateBack() })
            }

            HelpDestination.GplText -> NavEntry(destination) {
                BackdropPause("help")
                LicenseTextScreen(licenseId = null, gplText = true, onBackClick = { navigateBack() })
            }

            HelpDestination.Privacy -> NavEntry(destination) {
                BackdropPause("help")
                PrivacyScreen(onBackClick = { navigateBack() })
            }

            else -> throw IllegalStateException(
                "No help page for ${destination::class.qualifiedName}"
            )
        }
    }
}

@Composable
private fun HelpFaqScreen(
    onBackClick: () -> Unit,
    onAboutClick: () -> Unit,
    onTroubleshootingClick: () -> Unit,
    troubleshootingFlight: TransitionRecipe.Flight?,
    aboutFlight: TransitionRecipe.Flight,
) {
    val faqItems = remember {
        listOf(
            FaqItem(Res.string.is_there_documenation, Res.string.is_there_documenation_answer, subtitleRes = Res.string.faq_subtitle_documentation, containsLink = true),
            FaqItem(Res.string.how_about_privacy, Res.string.how_about_privacy_answer, subtitleRes = Res.string.faq_subtitle_privacy),
            FaqItem(Res.string.faq_enable_service_question, Res.string.faq_enable_service_answer, subtitleRes = Res.string.faq_subtitle_service),
            FaqItem(Res.string.faq_connect_camera_question, Res.string.faq_connect_camera_answer, subtitleRes = Res.string.faq_subtitle_connect),
            FaqItem(Res.string.faq_camera_not_appearing_question, Res.string.faq_camera_not_appearing_answer, subtitleRes = Res.string.faq_subtitle_appearing),
            FaqItem(Res.string.faq_camera_not_connecting_question, Res.string.faq_camera_not_connecting_answer, subtitleRes = Res.string.faq_subtitle_connecting),
            FaqItem(Res.string.faq_permissions_question, Res.string.faq_permissions_answer, subtitleRes = Res.string.faq_subtitle_permissions),
            FaqItem(Res.string.faq_gps_accuracy_question, Res.string.faq_gps_accuracy_answer, subtitleRes = Res.string.faq_subtitle_accuracy),
            FaqItem(Res.string.faq_background_work_question, Res.string.faq_background_work_answer, subtitleRes = Res.string.faq_subtitle_background),
            FaqItem(Res.string.faq_disconnects_question, Res.string.faq_disconnects_answer, subtitleRes = Res.string.faq_subtitle_disconnects),
        )
    }

    val listState = rememberLazyListState()
    val snackbar = rememberGlassSnackbarHostState()
    val open = rememberOpenExternalLink(snackbar)
    GlassPageScaffold(
        title = stringResource(Res.string.help_faq_title),
        onBackClick = onBackClick,
        scrolled = listState.isScrolledUnderTopBar,
    ) { innerPadding ->
        // Same-page host: a README or Issues link no app could open is reported here.
        GlassSnackbarHost(snackbar)
        val listTop = remember { mutableFloatStateOf(0f) }
        val barHeight = with(LocalDensity.current) { innerPadding.calculateTopPadding().toPx() }
        ScrollbarLazyColumn(
            modifier = Modifier.fillMaxSize().onGloballyPositioned { listTop.floatValue = it.positionInRoot().y },
            state = listState,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            scrollbarGutter = 0.dp,
            contentPadding = PaddingValues(
                start = AlphaDimens.screenMargin + innerPadding.calculateStartPadding(LocalLayoutDirection.current),
                end = AlphaDimens.screenMargin + innerPadding.calculateEndPadding(LocalLayoutDirection.current),
                top = 8.dp + innerPadding.calculateTopPadding(),
                bottom = 32.dp + innerPadding.calculateBottomPadding(),
            ),
        ) {
            item {
                SharedSettingsNavRow(
                    title = stringResource(Res.string.help_about_title),
                    description = stringResource(Res.string.m9_help_about_entry_desc),
                    onClick = onAboutClick,
                    sceneKey = aboutFlight.key,
                    sceneFallback = aboutFlight.fallback,
                    sceneTitleMinTop = { listTop.floatValue + barHeight },
                )
            }
            item {
                SharedSettingsNavRow(
                    title = stringResource(Res.string.guide_title),
                    description = stringResource(Res.string.guide_intro),
                    onClick = onTroubleshootingClick,
                    sceneKey = troubleshootingFlight?.key,
                    sceneFallback = troubleshootingFlight?.fallback ?: FallbackMotion.PushSlide,
                    sceneTitleMinTop = { listTop.floatValue + barHeight },
                )
            }

            items(faqItems) { faq ->
                FaqRow(faq = faq, initiallyExpanded = faq == faqItems.first(), open = open)
            }

            item {
                GlassCard {
                    Text(
                        text = stringResource(Res.string.help_need_more_title),
                        style = AlphaType.Heading,
                        color = AlphaTheme.colors.textPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(Res.string.help_need_more_description),
                        style = AlphaType.Body,
                        color = AlphaTheme.colors.textSecondary,
                    )
                }
            }
        }
    }
}

/** One expandable question; the documentation and issue links open through [open]. */
@Composable
private fun FaqRow(faq: FaqItem, initiallyExpanded: Boolean, open: (String) -> Unit) {
    SharedFaqRow(
        question = stringResource(faq.questionRes),
        subtitle = faq.subtitleRes?.let { stringResource(it) },
        initiallyExpanded = initiallyExpanded,
    ) {
        if (faq.containsLink) {
            val linkStyle = TextLinkStyles(
                style = SpanStyle(
                    color = AlphaTheme.colors.accent,
                    textDecoration = TextDecoration.Underline
                )
            )
            val answer = stringResource(faq.answerRes)
            val reportIssue = stringResource(Res.string.help_report_issue)
            // The listener keeps the link's style and URL semantics and only replaces the default
            // handler, which failed silently when no app could take the address.
            Text(
                text = buildAnnotatedString {
                    append(answer)
                    append("\n")
                    withLink(LinkAnnotation.Url(AlphaGpsLinks.README, linkStyle, linkInteractionListener = {
                        open(AlphaGpsLinks.README)
                    })) {
                        append(AlphaGpsLinks.REPOSITORY)
                    }
                    append("\n\n")
                    withLink(LinkAnnotation.Url(AlphaGpsLinks.ISSUES, linkStyle, linkInteractionListener = {
                        open(AlphaGpsLinks.ISSUES)
                    })) {
                        append(reportIssue)
                    }
                },
                style = AlphaType.Body,
                color = AlphaTheme.colors.textSecondary,
            )
        } else {
            Text(
                text = stringResource(faq.answerRes),
                style = AlphaType.Body,
                color = AlphaTheme.colors.textSecondary,
            )
        }
    }
}

/** Pages of the help sub-stack. */
internal sealed interface HelpDestination : NavKey {
    @Serializable
    data object Faq : HelpDestination

    @Serializable
    data object About : HelpDestination

    @Serializable
    data object Troubleshooting : HelpDestination

    @Serializable
    data object Licenses : HelpDestination

    @Serializable
    data class LicenseText(val id: String) : HelpDestination

    @Serializable
    data object GplText : HelpDestination

    @Serializable
    data object Privacy : HelpDestination
}
