package org.maurodata.api.facet

import groovy.transform.CompileStatic
import io.micronaut.core.annotation.Introspected

@CompileStatic
@Introspected
class DataComponentItemCreateDTO {
    String label
    String description
    String kind
    String dataType
    String value
}
