package org.maurodata.domain.overlay

import groovy.transform.CompileStatic

@CompileStatic
class OverlayApplicationFailure extends RuntimeException {
    enum Kind { BAD_REQUEST, CONFLICT, UNPROCESSABLE_ENTITY }

    final Kind kind

    OverlayApplicationFailure(Kind kind, String message) {
        super(message)
        this.kind = kind
    }
}
