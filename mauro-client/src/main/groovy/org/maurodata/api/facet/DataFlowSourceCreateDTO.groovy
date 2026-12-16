package org.maurodata.api.facet

import groovy.transform.CompileStatic
import io.micronaut.core.annotation.Introspected

@Introspected
@CompileStatic
class DataFlowSourceCreateDTO {
    String path
    Map<String, String> metadata = [:]
}
