package org.maurodata.api.facet

import groovy.transform.CompileStatic
import io.micronaut.core.annotation.Introspected

@CompileStatic
@Introspected
class DataComponentCreateDTO {
    String label
    /** Optional path to the same-DataModel component that this new component refines. */
    String refinesComponentPath
    List<DataComponentItemCreateDTO> items = []
    List<DataFlowSourceCreateDTO> consumes = []
    List<DataFlowSourceCreateDTO> produces = []
}
