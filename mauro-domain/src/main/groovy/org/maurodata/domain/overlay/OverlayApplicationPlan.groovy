package org.maurodata.domain.overlay

import groovy.transform.CompileStatic
import org.maurodata.domain.model.AdministeredItem

@CompileStatic
class OverlayApplicationPlan {
    int matchedActionCount
    int appliedCount
    OverlayApplicationSample sampleMatch
    List<OverlayAnnotationTrace> annotationTraces = []
    List<OverlayPlannedAction> actions = []
}

@CompileStatic
class OverlayApplicationSample {
    Overlay overlay
    OverlayRule rule
    AdministeredItem item
}

@CompileStatic
class OverlayAnnotationTrace {
    Overlay overlay
    OverlayRule rule
    OverlayAction action
    int matchedCount
    int appliedCount
    int wouldApplyCount
    List<String> matchedPaths = []
    boolean matchedPathsTruncated
}

@CompileStatic
class OverlayPlannedAction {
    Overlay overlay
    OverlayRule rule
    AdministeredItem item
    OverlayAction action
    String field
    OverlayAnnotationTrace annotationTrace
    OverlayActionOutcome outcome
}
