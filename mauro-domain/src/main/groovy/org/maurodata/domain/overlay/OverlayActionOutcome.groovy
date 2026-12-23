package org.maurodata.domain.overlay

import groovy.transform.CompileStatic
import org.maurodata.domain.facet.Annotation
import org.maurodata.domain.facet.Metadata

@CompileStatic
class OverlayActionOutcome {
    boolean accepted
    boolean itemChanged
    List<Metadata> metadataCreated = []
    List<Metadata> metadataUpdated = []
    List<Annotation> annotationsCreated = []
    List<Annotation> annotationsUpdated = []
}
