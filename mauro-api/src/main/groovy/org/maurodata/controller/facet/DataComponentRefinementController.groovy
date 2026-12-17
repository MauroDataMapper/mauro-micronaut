package org.maurodata.controller.facet

import groovy.transform.CompileStatic
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import io.swagger.v3.oas.annotations.Operation
import jakarta.inject.Inject
import org.maurodata.api.Paths
import org.maurodata.api.facet.DataComponentRefinementApi
import org.maurodata.api.facet.DataComponentRefinementCreateDTO
import org.maurodata.api.link.ItemLinkDTO
import org.maurodata.audit.Audit
import org.maurodata.domain.datamodel.DataComponent
import org.maurodata.domain.facet.ItemLink
import org.maurodata.service.path.DataComponentRefinementService
import org.maurodata.web.ListResponse

@CompileStatic
@Controller
@Secured(SecurityRule.IS_ANONYMOUS)
class DataComponentRefinementController implements DataComponentRefinementApi {
    @Inject DataComponentRefinementService refinementService

    @Override
    @Audit
    @Operation(operationId = 'listComponentRefinementRoots', summary = 'List root DataComponents',
        description = 'Lists model-level DataComponents that do not own a refinement link.')
    @Get(Paths.DATA_COMPONENT_REFINEMENT_ROOTS)
    ListResponse<DataComponent> listRootComponents(UUID dataModelId) {
        ListResponse.from(refinementService.listRoots(dataModelId))
    }

    @Override
    @Audit
    @Operation(operationId = 'listDataComponentRefinements', summary = 'List component refinements',
        description = 'Lists refinement links held by a DataComponent. The linked source path is not required to resolve.')
    @Get(Paths.DATA_COMPONENT_REFINEMENT_LIST)
    ListResponse<ItemLinkDTO> listRefinements(UUID dataModelId, UUID componentId) {
        ListResponse.from(refinementService.list(dataModelId, componentId).collect { ItemLink link -> toDTO(link) })
    }

    @Override
    @Audit(parentDomainType = DataComponent, parentIdParamName = 'componentId')
    @Operation(operationId = 'createDataComponentRefinement', summary = 'Create a component refinement link',
        description = 'Creates a refinement link after confirming its source resolves to a Component in the same DataModel.')
    @Post(Paths.DATA_COMPONENT_REFINEMENT_LIST)
    ItemLinkDTO createRefinement(UUID dataModelId, UUID componentId, @Body DataComponentRefinementCreateDTO request) {
        toDTO(refinementService.create(dataModelId, componentId, request?.path, request?.metadata))
    }

    @Override
    @Audit(parentDomainType = DataComponent, parentIdParamName = 'componentId', deletedObjectDomainType = ItemLink)
    @Operation(operationId = 'deleteDataComponentRefinement', summary = 'Delete a component refinement link',
        description = 'Deletes a refinement link owned by the supplied DataComponent.')
    @Delete(Paths.DATA_COMPONENT_REFINEMENT_ID)
    HttpResponse deleteRefinement(UUID dataModelId, UUID componentId, UUID id) {
        refinementService.delete(dataModelId, componentId, id) ?
            HttpResponse.status(HttpStatus.NO_CONTENT) : HttpResponse.status(HttpStatus.NOT_FOUND)
    }

    private static ItemLinkDTO toDTO(ItemLink link) {
        new ItemLinkDTO(id: link.id, type: link.type, path: link.path?.toString(), metadata: link.metadata ?: [:])
    }
}
