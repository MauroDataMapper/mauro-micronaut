package org.maurodata.plugin.exporter.json

import org.maurodata.domain.terminology.CodeSet
import org.maurodata.export.ExportModel
import org.maurodata.plugin.exporter.CodeSetExporterPlugin

import com.fasterxml.jackson.databind.ObjectMapper
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.visitor.GenericDomainTraversalVisitor
import org.maurodata.visitor.common.SmallExportVisitor
import org.maurodata.visitor.common.TreeifyVisitor

@CompileStatic
@Slf4j
@Singleton
class JsonCodeSetExporterPlugin implements CodeSetExporterPlugin {

    String version = '4.0.0'

    String displayName = 'JSON CodeSet Exporter'

    Boolean canExportMultipleDomains = true

    @Inject
    ObjectMapper objectMapper

    @Override
    byte[] exportModel(CodeSet codeSet) {
        ExportItemDates.applyDatePolicy(codeSet)
        ExportModel exportModel = new ExportModel(this)
        exportModel.codeSet = codeSet
        objectMapper.writeValueAsBytes(exportModel)
    }

    @Override
    String getFileExtension() {
        return ".json"
    }

    @Override
    String getFileName(CodeSet model) {
        return model.label + ".json"
    }

    @Override
    byte[] exportModels(Collection<CodeSet> codeSets) {
        List<CodeSet> topLevelItems = codeSets.toList()
        ExportModel exportModel = new ExportModel(this)
        if(topLevelItems.size() > 1) {
            exportModel.codeSets = topLevelItems
        } else {
            exportModel.codeSet = topLevelItems[0]
        }
        SmallExportVisitor smallExportVisitor = new SmallExportVisitor()
        GenericDomainTraversalVisitor visitor = new TreeifyVisitor() + smallExportVisitor

        topLevelItems.each { CodeSet codeSet ->
            smallExportVisitor.beginRoot(codeSet)
            try {
                codeSet.accept(visitor)
            } finally {
                smallExportVisitor.endRoot()
            }
        }
        objectMapper.writeValueAsBytes(exportModel)
    }

    @Override
    String getContentType() {
        "application/mauro.${CodeSet.simpleName.toLowerCase()}+json"
    }

}
