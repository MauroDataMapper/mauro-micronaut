package org.maurodata.plugin.exporter.json

import com.fasterxml.jackson.databind.ObjectMapper
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.domain.terminology.Terminology
import org.maurodata.export.ExportModel
import org.maurodata.plugin.exporter.TerminologyExporterPlugin
import org.maurodata.domain.model.Item
import org.maurodata.visitor.common.SmallExportVisitor
import org.maurodata.visitor.common.TreeifyVisitor

import java.time.Instant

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
        ExportItemDates.ensureTopLevelDates(terminology)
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
        Map<Item, List<Instant>> topLevelDates = ExportItemDates.captureTopLevelDates(topLevelItems)
        ExportModel exportModel = new ExportModel(this)
        if(topLevelItems.size() > 1) {
            exportModel.terminologies = topLevelItems
        } else {
            exportModel.terminology = topLevelItems[0]
        }
        def visitor = new TreeifyVisitor() + new SmallExportVisitor()

        topLevelItems.each { Terminology terminology ->
            terminology.accept(visitor)
        }
        ExportItemDates.restoreTopLevelDates(topLevelDates)
        objectMapper.writeValueAsBytes(exportModel)
    }
}
