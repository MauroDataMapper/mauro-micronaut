package org.maurodata.plugin.exporter.json

import org.maurodata.domain.terminology.CodeSet
import org.maurodata.export.ExportModel
import org.maurodata.plugin.exporter.CodeSetExporterPlugin

import com.fasterxml.jackson.databind.ObjectMapper
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.domain.model.Item
import org.maurodata.visitor.common.SmallExportVisitor
import org.maurodata.visitor.common.TreeifyVisitor

import java.time.Instant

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
        ExportItemDates.ensureTopLevelDates(codeSet)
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
        Map<Item, List<Instant>> topLevelDates = ExportItemDates.captureTopLevelDates(topLevelItems)
        ExportModel exportModel = new ExportModel(this)
        if(topLevelItems.size() > 1) {
            exportModel.codeSets = topLevelItems
        } else {
            exportModel.codeSet = topLevelItems[0]
        }
        def visitor = new TreeifyVisitor() + new SmallExportVisitor()

        topLevelItems.each { CodeSet codeSet ->
            codeSet.accept(visitor)
        }
        ExportItemDates.restoreTopLevelDates(topLevelDates)
        objectMapper.writeValueAsBytes(exportModel)
    }

    @Override
    String getContentType() {
        "application/mauro.${CodeSet.simpleName.toLowerCase()}+json"
    }

}
