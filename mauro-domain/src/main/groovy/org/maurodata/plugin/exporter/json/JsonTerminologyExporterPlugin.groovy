package org.maurodata.plugin.exporter.json

import com.fasterxml.jackson.databind.ObjectMapper
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.domain.terminology.Terminology
import org.maurodata.export.ExportModel
import org.maurodata.plugin.exporter.TerminologyExporterPlugin
import org.maurodata.visitor.GenericDomainTraversalVisitor
import org.maurodata.visitor.common.SmallExportVisitor
import org.maurodata.visitor.common.TreeifyVisitor

@CompileStatic
@Slf4j
@Singleton
class JsonTerminologyExporterPlugin implements TerminologyExporterPlugin {

    String version = '4.0.0'

    String displayName = 'JSON Terminology Exporter'

    Boolean canExportMultipleDomains = true

    @Inject
    ObjectMapper objectMapper

    @Override
    byte[] exportModel(Terminology terminology) {
        ExportItemDates.applyDatePolicy(terminology)
        ExportModel exportModel = new ExportModel(this)
        exportModel.terminology = terminology
        objectMapper.writeValueAsBytes(exportModel)
    }

    @Override
    String getFileExtension() {
        return ".json"
    }

    @Override
    String getContentType() {
        "application/mauro.${Terminology.simpleName.toLowerCase()}+json"
    }

    @Override
    String getFileName(Terminology model) {
        return model.label + ".json"
    }

    @Override
    byte[] exportModels(Collection<Terminology> terminologies) {
        List<Terminology> topLevelItems = terminologies.toList()
        ExportModel exportModel = new ExportModel(this)
        if(topLevelItems.size() > 1) {
            exportModel.terminologies = topLevelItems
        } else {
            exportModel.terminology = topLevelItems[0]
        }
        SmallExportVisitor smallExportVisitor = new SmallExportVisitor()
        GenericDomainTraversalVisitor visitor = new TreeifyVisitor() + smallExportVisitor

        topLevelItems.each { Terminology terminology ->
            smallExportVisitor.beginRoot(terminology)
            try {
                terminology.accept(visitor)
            } finally {
                smallExportVisitor.endRoot()
            }
        }
        objectMapper.writeValueAsBytes(exportModel)
    }
}
