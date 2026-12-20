package com.hereliesaz.mcpserved.ui

import com.hereliesaz.mcpserved.transport.Scope
import org.junit.Assert.assertEquals
import org.junit.Test

class GrantsModelTest {
    private fun row(pkg: String, label: String, scopes: Set<Scope> = emptySet(), system: Boolean = false,
                    cat: AppCategory = AppCategory.UNDEFINED) =
        MainViewModel.AppRow(pkg, label, scopes, system, cat, emptySet())

    private val apps = listOf(
        row("a.maps", "Maps", cat = AppCategory.MAPS),
        row("a.chat", "Chat", scopes = setOf(Scope.OBSERVE)),
        row("a.zip", "Zip", scopes = setOf(Scope.TYPE)),
        row("a.settings", "Settings", system = true),
        row("a.camera", "camera"),
    )

    @Test fun folderHoldsOnlyAuthorizedAppsAlphabetically() {
        assertEquals(listOf("Chat", "Zip"), GrantsModel.authorized(apps).map { it.label })
    }

    @Test fun pickerOffersUnauthorizedUserAppsAndHidesSystemByDefault() {
        assertEquals(listOf("camera", "Maps"), GrantsModel.addable(apps, "", showSystem = false).map { it.label })
    }

    @Test fun systemAppsAppearWhenToggledOn() {
        assertEquals(listOf("camera", "Maps", "Settings"), GrantsModel.addable(apps, "", showSystem = true).map { it.label })
    }

    @Test fun aSearchAlwaysReachesSystemApps() {
        assertEquals(listOf("Settings"), GrantsModel.addable(apps, "sett", showSystem = false).map { it.label })
    }

    @Test fun searchMatchesLabelOrPackageIgnoringCase() {
        assertEquals(listOf("camera"), GrantsModel.addable(apps, "CAM", showSystem = false).map { it.label })
        assertEquals(listOf("Maps"), GrantsModel.addable(apps, "a.maps", showSystem = false).map { it.label })
    }

    @Test fun anAlreadyAuthorizedAppIsNeverOffered() {
        assertEquals(emptyList<String>(), GrantsModel.addable(apps, "chat", showSystem = true).map { it.label })
    }

    @Test fun categoryChipsOnlyForKindsThatExist() {
        assertEquals(listOf(AppCategory.MAPS, AppCategory.UNDEFINED), GrantsModel.presentCategories(apps))
        assertEquals(listOf("Maps"), GrantsModel.addable(apps, "", showSystem = true, categories = setOf(AppCategory.MAPS)).map { it.label })
    }
}
