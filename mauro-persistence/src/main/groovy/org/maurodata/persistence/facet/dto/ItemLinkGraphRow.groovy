package org.maurodata.persistence.facet.dto

import groovy.transform.CompileStatic
import groovy.transform.MapConstructor
import io.micronaut.core.annotation.Introspected
import io.micronaut.data.annotation.TypeDef
import io.micronaut.data.model.DataType

/** Narrow database projection used while traversing ItemLink graphs. */
@CompileStatic
@Introspected
@MapConstructor(includeSuperFields = true, includeSuperProperties = true, noArg = true)
class ItemLinkGraphRow {
    UUID id
    UUID targetId
    String targetDomainType
    String type
    String path
    @TypeDef(type = DataType.JSON)
    Map<String, String> metadata
}
