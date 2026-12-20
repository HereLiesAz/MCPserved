package com.hereliesaz.mcpserved.ui

/**
 * What the Grants screen shows, as plain functions so it is testable without a device.
 *
 * The screen follows the launcher-folder pattern everyone already knows: a folder holds
 * the apps that are in it, and a separate picker adds more. [authorized] is the folder;
 * [addable] is the picker's list.
 */
object GrantsModel {

    /** The apps already in the folder, alphabetical. */
    fun authorized(apps: List<MainViewModel.AppRow>): List<MainViewModel.AppRow> =
        apps.filter { it.scopes.isNotEmpty() }.sortedBy { it.label.lowercase() }

    /**
     * The apps the picker offers: everything not yet in the folder, alphabetical.
     *
     * System apps are hidden unless [showSystem] is on, or the user is searching: a typed
     * query always searches everything, so Settings or the dialer are one search away
     * without cluttering the default list.
     */
    fun addable(
        apps: List<MainViewModel.AppRow>,
        query: String,
        showSystem: Boolean,
        categories: Set<AppCategory> = emptySet(),
    ): List<MainViewModel.AppRow> {
        val q = query.trim()
        return apps
            .filter { it.scopes.isEmpty() }
            .filter { showSystem || q.isNotEmpty() || !it.isSystem }
            .filter { q.isEmpty() || it.label.contains(q, true) || it.pkg.contains(q, true) }
            .filter { categories.isEmpty() || it.category in categories }
            .sortedBy { it.label.lowercase() }
    }

    /** Only offer a category chip for a kind of app that is actually in [rows]. */
    fun presentCategories(rows: List<MainViewModel.AppRow>): List<AppCategory> =
        AppCategory.entries.filter { cat -> rows.any { it.category == cat } }
}
