package com.nuvio.tv.ui.screens.search

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.tmdb.PersonSearchResult
import com.nuvio.tv.domain.model.MetaCastMember
import com.nuvio.tv.ui.screens.detail.CastSection

/** The saved-focus key of the people row, apart from the catalog rows' keys. */
internal const val SEARCH_PEOPLE_ROW_KEY = "__search_people"

/**
 * The people matching the search, as a row of the round cast cards of Details above the titles.
 * Port of NuvioTVOS `SearchPeopleRow`. Selecting one opens their Person page.
 */
@Composable
internal fun SearchPeopleRow(
    people: List<PersonSearchResult>,
    sectionFocusRequester: FocusRequester,
    upFocusRequester: FocusRequester,
    restorePersonId: Int?,
    restoreFocusToken: Int,
    onRestoreFocusHandled: () -> Unit,
    onPersonFocused: () -> Unit,
    onPersonClick: (PersonSearchResult) -> Unit,
    modifier: Modifier = Modifier
) {
    val departmentActing = stringResource(R.string.search_people_department_acting)
    val departmentDirecting = stringResource(R.string.cast_role_director)
    val departmentWriting = stringResource(R.string.search_people_department_writing)
    val members = remember(people, departmentActing, departmentDirecting, departmentWriting) {
        people.map { person ->
            MetaCastMember(
                name = person.name,
                character = person.knownForTitle ?: when (person.knownForDepartment) {
                    "Acting" -> departmentActing
                    "Directing" -> departmentDirecting
                    "Writing" -> departmentWriting
                    else -> person.knownForDepartment
                },
                photo = person.profileUrl,
                tmdbId = person.tmdbId
            )
        }
    }
    val peopleById = remember(people) { people.associateBy { it.tmdbId } }
    val listState = rememberLazyListState()

    CastSection(
        cast = members,
        listState = listState,
        modifier = modifier,
        title = stringResource(R.string.search_people_title),
        upFocusRequester = upFocusRequester,
        sectionFocusRequester = sectionFocusRequester,
        restorePersonId = restorePersonId,
        restoreFocusToken = restoreFocusToken,
        onRestoreFocusHandled = onRestoreFocusHandled,
        onCastMemberFocused = { onPersonFocused() },
        onCastMemberClick = { member ->
            member.tmdbId?.let(peopleById::get)?.let(onPersonClick)
        },
        windowResetKey = people.firstOrNull()?.tmdbId?.toString()
    )
}

/** Whether a person's page should open on their crew credits rather than their acting. */
internal fun PersonSearchResult.prefersCrewCredits(): Boolean =
    knownForDepartment != null && knownForDepartment != "Acting"
