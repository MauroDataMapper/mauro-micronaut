package org.maurodata.api.facet

import io.micronaut.core.annotation.NonNull
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Delete
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import org.maurodata.api.MauroApi
import org.maurodata.api.Paths
import org.maurodata.api.link.ItemLinkDTO
import org.maurodata.domain.datamodel.DataComponent
import org.maurodata.web.ListResponse

@MauroApi
interface DataComponentRefinementApi {
    @Get(Paths.DATA_COMPONENT_REFINEMENT_ROOTS)
    ListResponse<DataComponent> listRootComponents(@NonNull UUID dataModelId)

    @Get(Paths.DATA_COMPONENT_REFINEMENT_LIST)
    ListResponse<ItemLinkDTO> listRefinements(@NonNull UUID dataModelId, @NonNull UUID componentId)

    @Post(Paths.DATA_COMPONENT_REFINEMENT_LIST)
    ItemLinkDTO createRefinement(@NonNull UUID dataModelId, @NonNull UUID componentId,
                                 @Body @NonNull DataComponentRefinementCreateDTO request)

    @Delete(Paths.DATA_COMPONENT_REFINEMENT_ID)
    HttpResponse deleteRefinement(@NonNull UUID dataModelId, @NonNull UUID componentId, @NonNull UUID id)
}
