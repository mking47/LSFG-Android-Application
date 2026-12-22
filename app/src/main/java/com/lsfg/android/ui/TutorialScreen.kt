package com.lsfg.android.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavHostController
import com.lsfg.android.R
import com.lsfg.android.ui.components.IconBadge
import com.lsfg.android.ui.components.LsfgCard
import com.lsfg.android.ui.components.LsfgTopBar
import com.lsfg.android.ui.theme.LsfgPrimary

/**
 * One step of the tutorial. Add new entries to [tutorialSteps] below as you
 * drop screenshots into res/drawable-nodpi.
 */
private data class TutorialStep(
    @androidx.annotation.StringRes val titleRes: Int,
    @androidx.annotation.StringRes val descriptionRes: Int,
    @DrawableRes val image: Int?,
)

/**
 * Tutorial entries. Replace the placeholder list with your own steps:
 *
 *   TutorialStep(
 *       title = "Step 1 — Pick the DLL",
 *       description = "Long description shown under the screenshot.",
 *       image = R.drawable.tutorial_step_1,
 *   ),
 *
 * Drop the PNG/JPG files into LSFG-Android/app/src/main/res/drawable-nodpi/
 * (any density-agnostic folder works) and reference them via R.drawable.<name>.
 * Leave [image] = null to render a text-only step.
 */
private val tutorialSteps: List<TutorialStep> = listOf(
    TutorialStep(
        titleRes = R.string.tutorial_step_1_title,
        descriptionRes = R.string.tutorial_step_1_desc,
        image = R.drawable.tutorial_step_1,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_2_title,
        descriptionRes = R.string.tutorial_step_2_desc,
        image = R.drawable.tutorial_step_2,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_3_title,
        descriptionRes = R.string.tutorial_step_3_desc,
        image = R.drawable.tutorial_step_3,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_4_title,
        descriptionRes = R.string.tutorial_step_4_desc,
        image = R.drawable.tutorial_step_4,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_5_title,
        descriptionRes = R.string.tutorial_step_5_desc,
        image = R.drawable.tutorial_step_5,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_6_title,
        descriptionRes = R.string.tutorial_step_6_desc,
        image = R.drawable.tutorial_step_6,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_7_title,
        descriptionRes = R.string.tutorial_step_7_desc,
        image = R.drawable.tutorial_step_7,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_8_title,
        descriptionRes = R.string.tutorial_step_8_desc,
        image = R.drawable.tutorial_step_8,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_9_title,
        descriptionRes = R.string.tutorial_step_9_desc,
        image = R.drawable.tutorial_step_9,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_10_title,
        descriptionRes = R.string.tutorial_step_10_desc,
        image = R.drawable.tutorial_step_10,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_11_title,
        descriptionRes = R.string.tutorial_step_11_desc,
        image = R.drawable.tutorial_step_11,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_12_title,
        descriptionRes = R.string.tutorial_step_12_desc,
        image = R.drawable.tutorial_step_12,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_13_title,
        descriptionRes = R.string.tutorial_step_13_desc,
        image = R.drawable.tutorial_step_13,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_14_title,
        descriptionRes = R.string.tutorial_step_14_desc,
        image = R.drawable.tutorial_step_14,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_15_title,
        descriptionRes = R.string.tutorial_step_15_desc,
        image = R.drawable.tutorial_step_15,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_16_title,
        descriptionRes = R.string.tutorial_step_16_desc,
        image = R.drawable.tutorial_step_16,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_17_title,
        descriptionRes = R.string.tutorial_step_17_desc,
        image = R.drawable.tutorial_step_17,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_18_title,
        descriptionRes = R.string.tutorial_step_18_desc,
        image = R.drawable.tutorial_step_18,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_19_title,
        descriptionRes = R.string.tutorial_step_19_desc,
        image = R.drawable.tutorial_step_19,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_20_title,
        descriptionRes = R.string.tutorial_step_20_desc,
        image = R.drawable.tutorial_step_20,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_21_title,
        descriptionRes = R.string.tutorial_step_21_desc,
        image = R.drawable.tutorial_step_21,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_22_title,
        descriptionRes = R.string.tutorial_step_22_desc,
        image = R.drawable.tutorial_step_22,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_23_title,
        descriptionRes = R.string.tutorial_step_23_desc,
        image = R.drawable.tutorial_step_23,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_24_title,
        descriptionRes = R.string.tutorial_step_24_desc,
        image = R.drawable.tutorial_step_24,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_25_title,
        descriptionRes = R.string.tutorial_step_25_desc,
        image = R.drawable.tutorial_step_25,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_26_title,
        descriptionRes = R.string.tutorial_step_26_desc,
        image = R.drawable.tutorial_step_26,
    ),
    TutorialStep(
        titleRes = R.string.tutorial_step_27_title,
        descriptionRes = R.string.tutorial_step_27_desc,
        image = R.drawable.tutorial_step_27,
    ),
)
@Composable
fun TutorialScreen(nav: NavHostController) {
    var zoomedImage by remember { mutableStateOf<Int?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp),
    ) {
        LsfgTopBar(
            title = stringResource(R.string.nav_tutorial),
            onBack = { nav.popBackStack() },
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 4.dp),
            ) {
                IconBadge(icon = Icons.Filled.School, tint = LsfgPrimary, size = 56.dp)
            }

            LsfgCard(accent = true) {
                Text(
                    text = stringResource(R.string.tutorial_subtitle).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = LsfgPrimary,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.tutorial_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            if (tutorialSteps.isEmpty()) {
                LsfgCard {
                    Text(
                        text = stringResource(R.string.tutorial_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                tutorialSteps.forEachIndexed { index, step ->
                    TutorialStepCard(
                        index = index + 1,
                        step = step,
                        onImageClick = { res -> zoomedImage = res },
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    zoomedImage?.let { res ->
        Dialog(
            onDismissRequest = { zoomedImage = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { zoomedImage = null },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(id = res),
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    contentScale = ContentScale.Fit,
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(20.dp)
                        .size(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { zoomedImage = null },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.common_close),
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun TutorialStepCard(
    index: Int,
    step: TutorialStep,
    onImageClick: (Int) -> Unit,
) {
    LsfgCard {
        Text(
            text = stringResource(R.string.tutorial_step_header, index.toString().padStart(2, '0')),
            style = MaterialTheme.typography.labelSmall,
            color = LsfgPrimary,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(step.titleRes),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (step.image != null) {
            Spacer(Modifier.height(12.dp))
            Image(
                painter = painterResource(id = step.image),
                contentDescription = stringResource(step.titleRes),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onImageClick(step.image) },
            )
        }
        if (step.descriptionRes != 0) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(step.descriptionRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
