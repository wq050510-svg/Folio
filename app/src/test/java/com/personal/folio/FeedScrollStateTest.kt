package com.personal.folio

import com.personal.folio.ui.viewmodel.FeedFilter
import com.personal.folio.ui.viewmodel.FeedQueryState
import com.personal.folio.ui.viewmodel.FeedScrollResetTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedScrollStateTest {

    @Test
    fun returningToSameFilter_doesNotTriggerScrollReset() {
        val tracker = FeedScrollResetTracker()
        val initial = FeedQueryState()

        // First entry under default filter should not force scrollToItem(0)
        assertFalse(tracker.shouldScrollToTop(initial.scrollResetVersion))

        // Switch to a category -> should request a single scroll reset
        val techFilter = FeedFilter.Category(categoryId = 2L, name = "科技与 AI")
        val switched = initial.withFilter(techFilter)
        assertEquals(1L, switched.scrollResetVersion)
        assertTrue(tracker.shouldScrollToTop(switched.scrollResetVersion))

        // Consume once when FeedScreen performs scrollToItem(0)
        tracker.markConsumed(switched.scrollResetVersion)
        assertFalse(tracker.shouldScrollToTop(switched.scrollResetVersion))

        // Simulate leaving FeedScreen -> opening an article -> pressing back to same category:
        // FeedScreen re-enters composition with the exact same scrollResetVersion.
        assertFalse(tracker.shouldScrollToTop(switched.scrollResetVersion))

        // Re-selecting the already active filter does not increment scrollResetVersion
        val reselected = switched.withFilter(techFilter)
        assertEquals(switched.scrollResetVersion, reselected.scrollResetVersion)
        assertFalse(tracker.shouldScrollToTop(reselected.scrollResetVersion))
    }

    @Test
    fun switchingCategoriesAndTogglingUnreadOnly_resetsOncePerExplicitChange() {
        val tracker = FeedScrollResetTracker()
        var query = FeedQueryState()

        // 1. Switch to Starred
        query = query.withFilter(FeedFilter.Starred)
        assertTrue(tracker.shouldScrollToTop(query.scrollResetVersion))
        tracker.markConsumed(query.scrollResetVersion)
        assertFalse(tracker.shouldScrollToTop(query.scrollResetVersion))

        // 2. Toggle unreadOnly ON -> should reset once
        query = query.withToggledUnreadOnly()
        assertTrue(query.unreadOnly)
        assertEquals(2L, query.scrollResetVersion)
        assertTrue(tracker.shouldScrollToTop(query.scrollResetVersion))
        tracker.markConsumed(query.scrollResetVersion)
        assertFalse(tracker.shouldScrollToTop(query.scrollResetVersion))

        // 3. Back navigation while unreadOnly stays ON -> must keep scroll position
        assertFalse(tracker.shouldScrollToTop(query.scrollResetVersion))

        // 4. Switch back to All -> should reset once
        query = query.withFilter(FeedFilter.All)
        assertEquals(3L, query.scrollResetVersion)
        assertTrue(tracker.shouldScrollToTop(query.scrollResetVersion))
        tracker.markConsumed(query.scrollResetVersion)
        assertFalse(tracker.shouldScrollToTop(query.scrollResetVersion))

        // 5. Out-of-order stale version never regresses consumedVersion
        tracker.markConsumed(1L)
        assertEquals(3L, tracker.consumedVersion)
        assertFalse(tracker.shouldScrollToTop(3L))
    }
}
