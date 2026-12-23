package org.maurodata.test.visitor

import org.maurodata.domain.datamodel.DataClass
import org.maurodata.domain.datamodel.DataModel
import org.maurodata.domain.folder.Folder
import org.maurodata.domain.model.Model
import org.maurodata.plugin.exporter.json.ExportItemDates
import org.maurodata.visitor.common.SmallExportVisitor
import spock.lang.Specification

import java.time.Instant

class SmallExportVisitorSpec extends Specification {

    void 'clears descendant dates when their VersionedFolder is included in the export'() {
        given:
        Instant ownerCreated = Instant.parse('2026-01-01T00:00:00Z')
        Instant ownerUpdated = Instant.parse('2026-01-02T00:00:00Z')
        Instant childDate = Instant.parse('2026-01-03T00:00:00Z')
        Folder versionedFolder = new Folder(branchName: 'main', dateCreated: ownerCreated, lastUpdated: ownerUpdated)
        DataModel dataModel = new DataModel(dateCreated: childDate, lastUpdated: childDate)
        DataClass dataClass = new DataClass(dateCreated: childDate, lastUpdated: childDate)
        dataModel.folder = versionedFolder
        dataModel.dataClasses = [dataClass]
        dataClass.dataModel = dataModel
        versionedFolder.dataModels = [dataModel]
        Set<Model> includedVersionedFolders =
            Collections.newSetFromMap(new IdentityHashMap<Model, Boolean>())
        includedVersionedFolders.add(versionedFolder)
        SmallExportVisitor visitor = new SmallExportVisitor()

        when:
        visitor.beginRoot(versionedFolder, includedVersionedFolders)
        try {
            versionedFolder.accept(visitor)
        } finally {
            visitor.endRoot()
        }

        then:
        versionedFolder.dateCreated == ownerCreated
        versionedFolder.lastUpdated == ownerUpdated
        dataModel.dateCreated == null
        dataModel.lastUpdated == null
        dataClass.dateCreated == null
        dataClass.lastUpdated == null
    }

    void 'standalone model keeps its dates and fills missing fields from its external VersionedFolder owner'() {
        given:
        Instant ownerCreated = Instant.parse('2026-02-01T00:00:00Z')
        Instant modelCreated = Instant.parse('2026-02-03T00:00:00Z')
        Folder versionedFolder = new Folder(branchName: 'main', dateCreated: ownerCreated)
        DataModel dataModel = new DataModel(folder: versionedFolder, dateCreated: modelCreated)
        SmallExportVisitor visitor = new SmallExportVisitor()

        when:
        visitor.beginRoot(dataModel)
        try {
            dataModel.accept(visitor)
        } finally {
            visitor.endRoot()
        }

        then:
        dataModel.dateCreated == modelCreated
        versionedFolder.lastUpdated != null
        dataModel.lastUpdated == versionedFolder.lastUpdated
    }


    void 'date-only export policy preserves other model fields while applying owner date rules'() {
        given:
        Folder versionedFolder = new Folder(
            branchName: 'main',
            label: 'Versioned folder',
            dateCreated: Instant.parse('2026-04-01T00:00:00Z'),
            lastUpdated: Instant.parse('2026-04-02T00:00:00Z')
        )
        DataModel dataModel = new DataModel(
            label: 'Standalone model',
            folder: versionedFolder,
            dateCreated: Instant.parse('2026-04-03T00:00:00Z'),
            lastUpdated: Instant.parse('2026-04-04T00:00:00Z')
        )
        versionedFolder.dataModels = [dataModel]

        when:
        ExportItemDates.applyDatePolicy(versionedFolder)

        then:
        versionedFolder.label == 'Versioned folder'
        dataModel.label == 'Standalone model'
        dataModel.dateCreated == null
        dataModel.lastUpdated == null
    }

    void 'clears standalone model dates when its VersionedFolder ancestor is included elsewhere in the export'() {
        given:
        Folder versionedFolder = new Folder(
            branchName: 'main',
            dateCreated: Instant.parse('2026-03-01T00:00:00Z'),
            lastUpdated: Instant.parse('2026-03-02T00:00:00Z')
        )
        DataModel dataModel = new DataModel(
            folder: versionedFolder,
            dateCreated: Instant.parse('2026-03-03T00:00:00Z'),
            lastUpdated: Instant.parse('2026-03-04T00:00:00Z')
        )
        Set<Model> includedVersionedFolders =
            Collections.newSetFromMap(new IdentityHashMap<Model, Boolean>())
        includedVersionedFolders.add(versionedFolder)
        SmallExportVisitor visitor = new SmallExportVisitor()

        when:
        visitor.beginRoot(dataModel, includedVersionedFolders)
        try {
            dataModel.accept(visitor)
        } finally {
            visitor.endRoot()
        }

        then:
        dataModel.dateCreated == null
        dataModel.lastUpdated == null
    }

    void 'unversioned root models receive dates even before branch information is assigned'() {
        given:
        DataModel dataModel = new DataModel()
        SmallExportVisitor visitor = new SmallExportVisitor()

        when:
        visitor.beginRoot(dataModel)
        try {
            dataModel.accept(visitor)
        } finally {
            visitor.endRoot()
        }

        then:
        dataModel.dateCreated != null
        dataModel.lastUpdated != null
    }
}
