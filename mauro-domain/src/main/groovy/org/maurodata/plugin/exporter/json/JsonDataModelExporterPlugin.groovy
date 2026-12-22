package org.maurodata.plugin.exporter.json

import com.fasterxml.jackson.databind.ObjectMapper
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.domain.datamodel.DataModel
import org.maurodata.domain.model.Item
import org.maurodata.export.ExportModel
import org.maurodata.plugin.exporter.DataModelExporterPlugin
import org.maurodata.visitor.common.SmallExportVisitor
import org.maurodata.visitor.common.TreeifyVisitor

import java.time.Instant

@CompileStatic
@Slf4j
@Singleton
class JsonDataModelExporterPlugin implements DataModelExporterPlugin {

    String version = '4.0.0'

    String displayName = 'JSON DataModel Exporter'

    Boolean canExportMultipleDomains = true

    @Inject
    ObjectMapper objectMapper

    @Override
    byte[] exportModel(DataModel dataModel) {
        ExportItemDates.ensureTopLevelDates(dataModel)
        ExportModel exportModel = new ExportModel(this)
        exportModel.dataModel = dataModel
        objectMapper.writeValueAsBytes(exportModel)
    }

    @Override
    String getFileExtension() {
        return ".json"
    }

    @Override
    String getFileName(DataModel model) {
        return model.label + ".json"
    }

    @Override
    byte[] exportModels(Collection<DataModel> dataModels) {
        List<DataModel> topLevelModels = dataModels.toList()
        Map<Item, List<Instant>> topLevelDates =
            ExportItemDates.captureTopLevelDates(topLevelModels)

        ExportModel exportModel = new ExportModel(this)
        if(topLevelModels.size() > 1) {
            exportModel.dataModels = topLevelModels
        } else {
            exportModel.dataModel = topLevelModels[0]
        }
        def visitor = new TreeifyVisitor() + new SmallExportVisitor()

        topLevelModels.each { DataModel dataModel ->
            dataModel.accept(visitor)
        }
        ExportItemDates.restoreTopLevelDates(topLevelDates)
        objectMapper.writeValueAsBytes(exportModel)
    }

    @Override
    String getContentType() {
        "application/mauro.${DataModel.simpleName.toLowerCase()}+json"
    }
}
