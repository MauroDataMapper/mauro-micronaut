package org.maurodata.api.facet

import groovy.transform.CompileStatic
import io.micronaut.core.annotation.Introspected

@CompileStatic
@Introspected
class DataComponentRefinementCreateDTO {
    /** Same-DataModel path to the abstract source Component. */
    String path
    Map<String, String> metadata = [:]
}
