package com.lyd.odb

import java.util.UUID

enum class DisplayType { NUMBER, DIAL }
data class Gauge(val id: String = UUID.randomUUID().toString(), val signal: Signal, val type: DisplayType)
data class DashboardPage(val id: String = UUID.randomUUID().toString(), val name: String, val gauges: List<Gauge> = emptyList())
data class DashboardProfile(val id: String = UUID.randomUUID().toString(), val name: String, val pages: List<DashboardPage>) {
    fun copyAs(name: String) = DashboardProfile(name = name, pages = pages.map { page ->
        DashboardPage(name = page.name, gauges = page.gauges.map { it.copy(id = UUID.randomUUID().toString()) })
    })
}
data class DashboardLayouts(val profiles: List<DashboardProfile>, val activeId: String) {
    val active: DashboardProfile get() = profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    fun select(id: String) = if (profiles.any { it.id == id }) copy(activeId = id) else this
    fun add(profile: DashboardProfile) = copy(profiles = profiles + profile, activeId = profile.id)
    fun delete(id: String): DashboardLayouts {
        val remaining = profiles.filterNot { it.id == id }
        if (remaining.isEmpty()) return this
        return copy(profiles = remaining, activeId = if (activeId == id) remaining.first().id else activeId)
    }
    fun updateProfile(id: String, transform: (DashboardProfile) -> DashboardProfile) =
        copy(profiles = profiles.map { if (it.id == id) transform(it) else it })
    fun updatePage(profileId: String, pageId: String, transform: (DashboardPage) -> DashboardPage) =
        updateProfile(profileId) { p -> p.copy(pages = p.pages.map { if (it.id == pageId) transform(it) else it }) }
    fun removePage(profileId: String, pageId: String) = updateProfile(profileId) { p ->
        if (p.pages.size <= 1) p else p.copy(pages = p.pages.filterNot { it.id == pageId })
    }
    companion object {
        fun migrate(gauges: List<Gauge>) = DashboardLayouts(listOf(
            DashboardProfile("default", "Default", listOf(DashboardPage("default-page", "Main", gauges)))
        ), "default")
    }
}
