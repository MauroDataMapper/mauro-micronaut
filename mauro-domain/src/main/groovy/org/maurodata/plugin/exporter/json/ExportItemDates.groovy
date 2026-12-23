package org.maurodata.plugin.exporter.json

import groovy.transform.CompileStatic
import org.maurodata.domain.folder.Folder
import org.maurodata.domain.model.Item
import org.maurodata.domain.model.Model
import org.maurodata.visitor.common.SmallExportVisitor


@CompileStatic
final class ExportItemDates {
    private ExportItemDates() {
    }

    static void applyDatePolicy(Item root) {
        Set<Model> includedVersionedFolders =
            Collections.newSetFromMap(new IdentityHashMap<Model, Boolean>())
        if (root instanceof Folder) {
            addVersionedFolders((Folder) root, includedVersionedFolders)
        }

        SmallExportVisitor visitor = new SmallExportVisitor(false)
        visitor.beginRoot(root, includedVersionedFolders)
        try {
            root.accept(visitor)
        } finally {
            visitor.endRoot()
        }
    }

    private static void addVersionedFolders(Folder folder, Set<Model> versionedFolders) {
        if (folder.domainType == 'VersionedFolder') {
            versionedFolders.add(folder)
        }
        folder.childFolders.each { Folder childFolder -> addVersionedFolders(childFolder, versionedFolders) }
    }
}
