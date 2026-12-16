package org.maurodata.controller.link

import groovy.transform.CompileStatic
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.QueryValue
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import io.swagger.v3.oas.annotations.Operation
import jakarta.inject.Inject
import org.maurodata.api.Paths
import org.maurodata.api.link.ItemLinkGraphApi
import org.maurodata.api.link.ItemLinkGraphDTO
import org.maurodata.api.link.ItemLinkKindDTO
import org.maurodata.audit.Audit
import org.maurodata.controller.model.AdministeredItemReader
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.security.Role
import org.maurodata.security.AccessControlService
import org.maurodata.service.link.ItemLinkGraphService
import org.maurodata.web.ListResponse

@CompileStatic
@Controller
@Secured(SecurityRule.IS_ANONYMOUS)
class ItemLinkGraphController implements ItemLinkGraphApi, AdministeredItemReader {
    @Inject ItemLinkGraphService itemLinkGraphService
    @Inject AccessControlService accessControlService

    @Override
    @Audit
    @Operation(operationId = 'listSupportedItemLinkKinds', summary = 'List supported item link kinds', description = 'Returns link kinds available for item graph traversal.')
    @Get(Paths.ITEM_LINK_KINDS)
    ListResponse<ItemLinkKindDTO> listSupportedLinkKinds() {
        ListResponse.from(itemLinkGraphService.supportedKinds())
    }

    @Override
    @Audit
    @Operation(
        operationId = 'traverseIncomingItemLinks',
        summary = 'Traverse incoming item links for a graph',
        description = 'Returns a breadth-first graph following selected incoming links. Optional child, metadata, and annotation details are included when requested.'
    )
    @Get(Paths.ITEM_LINK_GRAPH)
    ItemLinkGraphDTO traverseIncomingLinks(String domainType, UUID domainId, @QueryValue('linkTypes') List<String> linkTypes,
                                           @QueryValue(value = 'includeChildren', defaultValue = 'false') boolean includeChildren,
                                           @QueryValue(value = 'includeMetadata', defaultValue = 'false') boolean includeMetadata,
                                           @QueryValue(value = 'includeAnnotations', defaultValue = 'false') boolean includeAnnotations) {
        AdministeredItem target = readAdministeredItem(domainType, domainId)
        accessControlService.checkRole(Role.READER, target)
        itemLinkGraphService.traverse(target, linkTypes, includeChildren, includeMetadata, includeAnnotations)
    }

    @Override
    @Audit
    @Operation(operationId = 'traverseOutgoingItemLinks', summary = 'Traverse outgoing item links for a graph',
        description = 'Returns a breadth-first graph following selected links whose source is the supplied item.')
    @Get(Paths.ITEM_LINK_OUTGOING_GRAPH)
    ItemLinkGraphDTO traverseOutgoingLinks(String domainType, UUID domainId, @QueryValue('linkTypes') List<String> linkTypes,
                                           @QueryValue(value = 'includeMetadata', defaultValue = 'false') boolean includeMetadata,
                                           @QueryValue(value = 'includeAnnotations', defaultValue = 'false') boolean includeAnnotations) {
        AdministeredItem source = readAdministeredItem(domainType, domainId)
        accessControlService.checkRole(Role.READER, source)
        itemLinkGraphService.traverseOutgoing(source, linkTypes, includeMetadata, includeAnnotations)
    }
}
