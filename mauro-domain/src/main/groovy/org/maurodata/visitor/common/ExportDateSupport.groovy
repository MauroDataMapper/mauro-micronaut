package org.maurodata.visitor.common

import groovy.transform.CompileStatic
import org.maurodata.domain.model.Item
import org.maurodata.domain.model.Model

import java.time.Instant

@CompileStatic
final class ExportDateSupport {

    private ExportDateSupport() {
    }

    static Model versionedFolderOwner(Model model) {
        Model owner = model.owner
        owner != null && owner != model && owner.domainType == 'VersionedFolder' ? owner : null
    }

    static void ensureOwnerDates(Model model) {
        ensureModelDates(model, null, null)
    }

    static void ensureModelDates(Model model, Instant fallbackDateCreated, Instant fallbackLastUpdated) {
        Instant now = Instant.now()
        if (model.dateCreated == null) {
            model.dateCreated = fallbackDateCreated != null ? fallbackDateCreated : now
        }
        if (model.lastUpdated == null) {
            model.lastUpdated = fallbackLastUpdated != null ? fallbackLastUpdated : now
        }
    }

    static void clearDates(Item item) {
        item.dateCreated = null
        item.lastUpdated = null
    }
}
