package org.maurodata.plugin.exporter.json

import groovy.transform.CompileStatic
import org.maurodata.domain.model.Item

import java.time.Instant
import java.util.IdentityHashMap

@CompileStatic
final class ExportItemDates {
    private ExportItemDates() {
    }

    static void ensureTopLevelDates(Item item) {
        Instant now = Instant.now()
        if (item.dateCreated == null) item.dateCreated = now
        if (item.lastUpdated == null) item.lastUpdated = now
    }

    static Map<Item, List<Instant>> captureTopLevelDates(Collection<? extends Item> items) {
        Map<Item, List<Instant>> dates = new IdentityHashMap<>()
        items.each { Item item ->
            ensureTopLevelDates(item)
            dates.put(item, [item.dateCreated, item.lastUpdated])
        }
        dates
    }

    static void restoreTopLevelDates(Map<Item, List<Instant>> dates) {
        dates.each { Item item, List<Instant> itemDates ->
            item.dateCreated = itemDates[0]
            item.lastUpdated = itemDates[1]
        }
    }
}
