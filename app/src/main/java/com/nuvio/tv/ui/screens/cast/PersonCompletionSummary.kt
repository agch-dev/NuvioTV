package com.nuvio.tv.ui.screens.cast

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.tmdb.PersonCompletion
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlin.math.floor
import kotlin.math.min

/**
 * Under a person's details: the share of their titles the user watched as a ring, the fan level
 * reached with a bar of the three levels, and the Completionist badge once everything is watched.
 * Not focusable, like the rest of the hero.
 */
@Composable
internal fun PersonCompletionSummary(
    completion: PersonCompletion,
    modifier: Modifier = Modifier
) {
    val accent = NuvioTheme.colors.Secondary
    val titles = stringResource(
        R.string.person_completion_titles,
        floor(completion.watched).toInt(),
        completion.total
    )
    val nextStep = nextStepText(completion)
    val levelTitle = completion.level.takeIf { it != PersonCompletion.Level.NONE }?.let { levelTitle(it) }
    val completionist = stringResource(R.string.person_completion_completionist)
    val description = listOfNotNull(
        titles,
        levelTitle,
        completionist.takeIf { completion.isComplete },
        nextStep
    ).joinToString(". ")

    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically
    ) {
        CompletionRing(completion = completion, color = accent)
        Column(
            modifier = Modifier.padding(start = NuvioTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
            ) {
                Text(
                    text = titles,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = NuvioTheme.colors.TextPrimary
                )
                if (levelTitle != null) LevelBadge(levelTitle, filled = false, color = accent)
                if (completion.isComplete) LevelBadge(completionist, filled = true, color = accent)
            }
            Text(
                text = nextStep,
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary
            )
            LevelsBar(
                completion = completion,
                color = accent,
                modifier = Modifier
                    .padding(top = NuvioTheme.spacing.xs)
                    .width(280.dp)
            )
        }
    }
}

@Composable
private fun levelTitle(level: PersonCompletion.Level): String = when (level) {
    PersonCompletion.Level.NONE -> ""
    PersonCompletion.Level.CURIOUS -> stringResource(R.string.person_completion_curious)
    PersonCompletion.Level.FAN -> stringResource(R.string.person_completion_fan)
    PersonCompletion.Level.SUPERFAN -> stringResource(R.string.person_completion_superfan)
}

/** The next level and how far it is; when there is none to reach, what is left to complete. */
@Composable
private fun nextStepText(completion: PersonCompletion): String {
    val next = completion.level.next
    val titles = completion.titlesToNextLevel
    if (next == null || titles == null) {
        if (completion.isComplete) return stringResource(R.string.person_completion_done)
        val left = completion.titlesLeft
        return if (left == 1) {
            stringResource(R.string.person_completion_left_one)
        } else {
            stringResource(R.string.person_completion_left_many, left)
        }
    }
    return if (titles == 1) {
        stringResource(R.string.person_completion_next_one, levelTitle(next))
    } else {
        stringResource(R.string.person_completion_next_many, titles, levelTitle(next))
    }
}

@Composable
private fun LevelBadge(title: String, filled: Boolean, color: Color) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (filled) color else color.copy(alpha = 0.16f))
            .border(BorderStroke(1.dp, color.copy(alpha = if (filled) 1f else 0.45f)), shape)
            .padding(horizontal = NuvioTheme.spacing.sm, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)
    ) {
        val content = if (filled) NuvioTheme.colors.OnSecondary else color
        if (filled) {
            Icon(
                imageVector = Icons.Filled.Verified,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(14.dp)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = content
        )
    }
}

/** Whole percent, never 100 before everything is watched. */
private fun percent(completion: PersonCompletion): Int =
    if (completion.isComplete) 100 else min(floor(completion.fraction * 100).toInt(), 99)

@Composable
private fun CompletionRing(completion: PersonCompletion, color: Color) {
    val track = NuvioTheme.colors.TextPrimary.copy(alpha = 0.16f)
    Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(56.dp)) {
            val stroke = 5.dp.toPx()
            val inset = stroke / 2
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 360f * completion.fraction.toFloat(),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round)
            )
        }
        Text(
            text = "${percent(completion)}%",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = NuvioTheme.colors.TextPrimary
        )
    }
}

@Composable
private fun LevelsBar(completion: PersonCompletion, color: Color, modifier: Modifier = Modifier) {
    val milestones = PersonCompletion.Level.milestones
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)) {
        Row(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
            milestones.forEachIndexed { index, level ->
                val lower = if (index == 0) 0.0 else milestones[index - 1].threshold
                val filled = (completion.fanFraction - lower) / (level.threshold - lower)
                // A segment fills up only once its level is reached (Fan and Superfan also need
                // enough lead and supporting roles).
                val progress = if (level <= completion.level) 1.0 else filled.coerceIn(0.0, 0.97)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(NuvioTheme.colors.TextPrimary.copy(alpha = 0.16f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress.toFloat())
                            .clip(RoundedCornerShape(50))
                            .background(color)
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
            milestones.forEach { level ->
                Text(
                    text = levelTitle(level),
                    style = MaterialTheme.typography.labelSmall,
                    color = NuvioTheme.colors.TextPrimary.copy(alpha = if (level <= completion.level) 0.7f else 0.4f),
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
