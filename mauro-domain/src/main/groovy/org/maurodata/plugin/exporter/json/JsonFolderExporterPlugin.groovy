package org.maurodata.plugin.exporter.json

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.domain.folder.Folder
import org.maurodata.domain.model.Model
import org.maurodata.export.ExportModel
import org.maurodata.plugin.JsonPluginConstants
import org.maurodata.plugin.exporter.FolderExporterPlugin
import org.maurodata.visitor.GenericDomainTraversalVisitor
import org.maurodata.visitor.common.SmallExportVisitor
import org.maurodata.visitor.common.TreeifyVisitor


@Slf4j
@Singleton
@CompileStatic
class JsonFolderExporterPlugin implements FolderExporterPlugin {

    String version = JsonPluginConstants.VERSION

    String displayName = 'JSON Folder Exporter'

    Boolean canExportMultipleDomains = true

    @Inject
    ObjectMapper objectMapper

    @Override
    byte[] exportModel(Folder folder) {
        ExportItemDates.applyDatePolicy(folder)
        Map<UUID, Folder> foldersMap = [:]
        addAllFoldersToMap(folder, foldersMap)

        ExportModel exportModel = new ExportModel(this)
        exportModel.folder = folder

        Map<UUID, JsonNode> folderNodesMap = [:]
        JsonNode exportModelNode = objectMapper.valueToTree(exportModel)
        addAllFoldersToMap(exportModelNode.get('folder'), folderNodesMap)

        // Export each Terminology as a separate object
        foldersMap.each {UUID folderId, Folder f ->
            List<JsonNode> terminologyNodes = f.terminologies.collect {objectMapper.valueToTree(it)}
            ((ObjectNode) folderNodesMap[folderId]).putArray('terminologies').addAll(terminologyNodes)
        }

        objectMapper.writeValueAsBytes(exportModelNode)
    }

    @Override
    String getFileExtension() {
        return ".json"
    }

    @Override
    String getFileName(Folder model) {
        return model.label + ".json"
    }

    @Override
    byte[] exportModels(Collection<Folder> folders) {
        List<Folder> topLevelFolders = folders.toList()
        ExportModel exportModel = new ExportModel(this)
        if(topLevelFolders.size() > 1) {
            exportModel.folders = topLevelFolders
        } else {
            exportModel.folder = topLevelFolders[0]
        }
        Set<Model> includedVersionedFolders =
            Collections.newSetFromMap(new IdentityHashMap<Model, Boolean>())
        topLevelFolders.each { Folder folder -> addVersionedFolders(folder, includedVersionedFolders) }
        SmallExportVisitor smallExportVisitor = new SmallExportVisitor()
        GenericDomainTraversalVisitor visitor = new TreeifyVisitor() + smallExportVisitor

        topLevelFolders.each { Folder folder ->
            smallExportVisitor.beginRoot(folder, includedVersionedFolders)
            try {
                folder.accept(visitor)
            } finally {
                smallExportVisitor.endRoot()
            }
        }
        objectMapper.writeValueAsBytes(exportModel)
    }

    private static void addVersionedFolders(Folder folder, Set<Model> versionedFolders) {
        if (folder.domainType == 'VersionedFolder') {
            versionedFolders.add(folder)
        }
        folder.childFolders.each { Folder childFolder -> addVersionedFolders(childFolder, versionedFolders) }
    }

    void addAllFoldersToMap(JsonNode folder, Map<UUID, JsonNode> foldersMap) {
        foldersMap[UUID.fromString(folder.get('id').asText())] = folder
        folder.get('childFolders')?.asList()?.each {addAllFoldersToMap(it, foldersMap)}
    }

    void addAllFoldersToMap(Folder folder, Map<UUID, Folder> foldersMap) {
        if (!folder.id) {
            folder.id = UUID.randomUUID()
        }
        foldersMap[folder.id] = folder
        folder.childFolders.each {addAllFoldersToMap(it, foldersMap)}
    }

    @Override
    String getContentType() {
        "application/mauro.${Folder.simpleName.toLowerCase()}+json"
    }
}
