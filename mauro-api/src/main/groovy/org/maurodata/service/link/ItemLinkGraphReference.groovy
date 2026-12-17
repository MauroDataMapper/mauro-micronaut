package org.maurodata.service.link

import groovy.transform.CompileStatic
import org.maurodata.domain.model.Path

@CompileStatic
class ItemLinkGraphReference {
    UUID id
    UUID targetId
    String targetDomainType
    String type
    Path sourcePath
    Map<String, String> metadata = [:]
}
