package org.maurodata.controller.model


import com.fasterxml.jackson.databind.ObjectMapper
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import io.micronaut.core.annotation.NonNull
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Part
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.http.exceptions.HttpException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.http.multipart.StreamingFileUpload
import io.micronaut.http.server.exceptions.InternalServerException
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import io.micronaut.transaction.annotation.Transactional
import jakarta.inject.Inject

import org.maurodata.ErrorHandler
import org.maurodata.FieldConstants
import org.maurodata.api.model.FieldPatchDataDTO
import org.maurodata.api.model.MergeDiffDTO
import org.maurodata.api.model.MergeFieldDiffDTO
import org.maurodata.api.model.MergeIntoDTO
import org.maurodata.api.model.ModelApi
import org.maurodata.api.model.ModelSuccessorRequestDTO
import org.maurodata.api.model.ModelVersionDTO
import org.maurodata.api.model.ModelVersionedRefDTO
import org.maurodata.api.model.ModelVersionedWithTargetsRefDTO
import org.maurodata.api.model.ObjectPatchDataDTO
import org.maurodata.api.model.PermissionsDTO
import org.maurodata.api.model.VersionLinkTargetDTO
import org.maurodata.controller.facet.EditController
import org.maurodata.domain.diff.ArrayDiff
import org.maurodata.domain.diff.CollectionDiff
import org.maurodata.domain.diff.FieldDiff
import org.maurodata.domain.diff.ObjectDiff
import org.maurodata.domain.facet.EditType
import org.maurodata.domain.facet.Facet
import org.maurodata.domain.facet.ReferenceFile
import org.maurodata.domain.facet.VersionLink
import org.maurodata.domain.folder.Folder
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.model.Item
import org.maurodata.domain.model.ItemReference
import org.maurodata.domain.model.ItemReferencer
import org.maurodata.domain.model.Model
import org.maurodata.domain.model.ModelService
import org.maurodata.domain.model.Path
import org.maurodata.domain.model.version.CreateNewVersionData
import org.maurodata.domain.model.version.FinaliseData
import org.maurodata.domain.model.version.ModelVersion
import org.maurodata.domain.model.version.VersionChangeType
import org.maurodata.domain.security.CatalogueUser
import org.maurodata.domain.security.Role
import org.maurodata.domain.security.UserGroup
import org.maurodata.domain.terminology.CodeSet
import org.maurodata.domain.terminology.Term
import org.maurodata.persistence.ContentsService
import org.maurodata.persistence.IdOnlyContentHandler
import org.maurodata.persistence.cache.AdministeredItemCacheableRepository
import org.maurodata.persistence.cache.FacetCacheableRepository
import org.maurodata.persistence.cache.ModelCacheableRepository
import org.maurodata.persistence.cache.ModelCacheableRepository.FolderCacheableRepository
import org.maurodata.persistence.facet.VersionLinkRepository

import org.maurodata.persistence.model.AdministeredItemRepository

import org.maurodata.plugin.MauroPluginService
import org.maurodata.plugin.exporter.ModelExporterPlugin
import org.maurodata.plugin.importer.FolderImporterPlugin
import org.maurodata.plugin.importer.ImportParameters
import org.maurodata.plugin.importer.ModelImporterPlugin
import org.maurodata.service.core.AuthorityService
import org.maurodata.service.model.ModelMembershipService
import org.maurodata.service.plugin.PluginService
import org.maurodata.util.exporter.ExporterUtils
import org.maurodata.utils.importer.ImporterUtils
import org.maurodata.visitor.common.RemoveIdVisitor
import org.maurodata.web.ListResponse
import org.reactivestreams.Publisher
import org.maurodata.web.PaginationParams

import java.lang.reflect.Method

@Slf4j
@CompileStatic
@Secured(SecurityRule.IS_ANONYMOUS)
abstract class ModelController<M extends Model> extends AdministeredItemController<M, Folder> implements ModelApi<M> {

    @Inject
    FacetCacheableRepository.VersionLinkCacheableRepository versionLinkCacheableRepository

    @Inject
    FacetCacheableRepository.ReferenceFileCacheableRepository referenceFileCacheableRepository

    @Inject
    FolderCacheableRepository folderCacheableRepository

    @Override
    List<String> getDisallowedProperties() {
        log.debug '***** ModelController::getDisallowedProperties *****'
        super.disallowedProperties +
        ['finalised', 'dateFinalised', 'readableByEveryone', 'readableByAuthenticatedUsers', 'modelType', 'deleted', 'folder']
    }

    @Override
    List<String> getDisallowedCreateProperties() {
        disallowedProperties - ['readableByEveryone', 'readableByAuthenticatedUsers']
    }

    @Inject
    List<AdministeredItemCacheableRepository> administeredItemRepositories

    @Inject
    MauroPluginService mauroPluginService

    @Inject
    ContentsService contentsService

    ModelService<M> modelService
    @Inject
    AuthorityService authorityService

    @Inject
    ObjectMapper objectMapper

    @Inject
    VersionLinkRepository versionLinkRepositoryUncached

    @Inject
    EditController editController


    @Inject
    ImporterUtils importerUtils

    ModelController(Class<M> modelClass, AdministeredItemCacheableRepository<M> modelRepository, FolderCacheableRepository folderRepository) {
        super(modelClass, modelRepository, folderRepository)
        this.itemClass = modelClass
        this.administeredItemRepository = modelRepository
        this.parentItemRepository = folderRepository
    }

    ModelController(Class<M> modelClass, AdministeredItemCacheableRepository<M> modelRepository, FolderCacheableRepository folderRepository,
                    ModelService modelService) {
        this(modelClass, modelRepository, folderRepository)
        this.modelService = modelService
    }

    M show(UUID id) {
        super.show(id)
    }

    @Transactional
    M create(@NonNull UUID folderId, @Body @NonNull M model) {
        model.authority = authorityService.getDefaultAuthority()
        setBranchName(folderId, model)
        super.create(folderId, model) as M
    }

    void setBranchName(UUID folderId, M model) {
        Folder folder = getFolderAncestors(folderId)
        if( folder &&
            !folder.branchName &&
            !folder.modelVersion &&
            !folder.inAVersionedFolder()) {
            model.branchName = Model.DEFAULT_BRANCH_NAME
        } else {
            model.branchName = null
        }
    }

    Folder getFolderAncestors(UUID folderId) {
        final Folder parentFolder = folderRepository.findById(folderId)
        if(parentFolder && parentFolder.parentFolder) {
            parentFolder.parentFolder = getFolderAncestors(parentFolder.parentFolder.id)
        }
        return parentFolder
    }

    @Transactional
    M update(UUID id, @Body @NonNull M model) {
        super.update(id, model) as M
    }

    @Transactional
    M moveFolder(UUID id, String destination) {
        M original = modelRepository.readById(id)
        accessControlService.checkRole(Role.CONTAINER_ADMIN, original)
        M updated = (M) original.deepClone()
        if (destination == 'root') {
            updated.folder = null
        } else {
            UUID destinationId
            try {
                destinationId = UUID.fromString(destination)
            } catch (IllegalArgumentException ignored) {
                throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Destination not "root" or a valid UUID')
            }
            Folder folder = folderRepository.readById(destinationId)
            accessControlService.checkRole(Role.EDITOR, folder)
            updated.folder = folder
        }
        pathRepository.readParentItems(original)
        if(updated.folder) {
            pathRepository.readParentItems(updated.folder)
        }
        // If the original model is in a versioned folder, it must be moved within the same versioned folder.
        if(original.owner?.id != updated.owner?.id) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Cannot move a model into or out of a versioned folder!')
        }
        if(updated.ancestors.find {it.id == updated.id}) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Cannot move a folder into one of its sub-folders!')
        }

        modelRepository.update(original, updated)
        pathRepository.readParentItems(updated)
        updated.updatePath()
        return updated
    }

    @Transactional
    HttpResponse delete(UUID id, @Body @Nullable M model, @Nullable Boolean permanent) {
        M modelToDelete = modelRepository.readById(id)

        if (modelToDelete == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Object not found for deletion")
        }

        accessControlService.checkRole(Role.CONTAINER_ADMIN, modelToDelete)

        // modelToDelete = (M) contentsService.loadWithContent(modelToDelete)
        if (model?.version) {
            modelToDelete.version = model.version
        }

        if (permanent) {
            contentsService.loadWithContent(modelToDelete)
            contentsService.deleteWithContent(modelToDelete)
        } else {
            modelToDelete.deleted(true)
            administeredItemRepository.update(modelToDelete)
        }
        HttpResponse.status(HttpStatus.NO_CONTENT)
    }

    @Transactional
    M putReadByAuthenticated(UUID id) {
        M modelToUse = (M) modelRepository.findById(id)

        if (modelToUse == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Object not found for readByAuthenticated")
        }

        accessControlService.checkRole(Role.CONTAINER_ADMIN, modelToUse)

        modelToUse.readableByAuthenticatedUsers(true)
        administeredItemRepository.update(modelToUse)

        modelToUse
    }

    @Transactional
    HttpResponse deleteReadByAuthenticated(UUID id) {
        M modelToUse = (M) modelRepository.findById(id)

        if (modelToUse == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Object not found for readByAuthenticated")
        }

        accessControlService.checkRole(Role.CONTAINER_ADMIN, modelToUse)

        modelToUse.readableByAuthenticatedUsers(false)
        administeredItemRepository.update(modelToUse)

        HttpResponse.status(HttpStatus.NO_CONTENT)
    }

    @Transactional
    M putReadByEveryone(UUID id) {
        M modelToUse = (M) modelRepository.findById(id)

        if (modelToUse == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Object not found for readByAuthenticated")
        }

        accessControlService.checkRole(Role.CONTAINER_ADMIN, modelToUse)

        modelToUse.readableByEveryone(true)
        administeredItemRepository.update(modelToUse)

        modelToUse
    }

    @Transactional
    HttpResponse deleteReadByEveryone(UUID id) {
        M modelToUse = (M) modelRepository.findById(id)

        if (modelToUse == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Object not found for readByAuthenticated")
        }

        accessControlService.checkRole(Role.CONTAINER_ADMIN, modelToUse)

        modelToUse.readableByEveryone(false)
        administeredItemRepository.update(modelToUse)

        HttpResponse.status(HttpStatus.NO_CONTENT)
    }

    ListResponse<M> listAll(@Nullable PaginationParams params = new PaginationParams()) {

        List<M> models = modelRepository.readAll()
        models = models.findAll {accessControlService.canDoRole(Role.READER, it)}
        ListResponse<M> listResponse = ListResponse.from(models, params) as ListResponse<M>
        listResponse.items.each {
            pathRepository.readParentItems(it)
            it.updatePath()
        }
        listResponse
    }

    @Transactional
    M finalise(UUID id, @Body FinaliseData finaliseData) {
        M model = modelRepository.findById(id)
        accessControlService.checkRole(Role.EDITOR, model)

        Model parentModel = getFinalisedParent(model)

        M finalised = modelService.finaliseModel(model, parentModel, finaliseData.version, finaliseData.versionChangeType, finaliseData.versionTag)
        modelRepository.update(finalised)
    }

    M createSuccessor(UUID id, @Body @NonNull ModelSuccessorRequestDTO request) {
        if (!request?.successorModelId) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, 'successorModelId is required')
        }
        if (id == request.successorModelId) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, 'A Model cannot be its own successor')
        }

        if (!modelRepository.readById(id) || !modelRepository.readById(request.successorModelId)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'Model not found')
        }
        M current = getExistingWithContent(id)
        M successor = getExistingWithContent(request.successorModelId)
        accessControlService.checkRole(Role.EDITOR, current)
        accessControlService.checkRole(Role.EDITOR, successor)
        pathRepository.readParentItems(current)
        pathRepository.readParentItems(successor)
        if (!current.is(current.getModelWithVersion())) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                'Only a Model that owns its versioning can be used as the predecessor for a successor')
        }
        if (!successor.is(successor.getModelWithVersion())) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                'The successor Model must own its versioning')
        }
        if (!current.finalised && current.branchName != Model.DEFAULT_BRANCH_NAME) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Only the main branch can be versioned')
        }
        if (successor.finalised || successor.modelVersion != null ||
            (successor.branchName && successor.branchName != Model.DEFAULT_BRANCH_NAME)) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                'The successor must be an unfinalised draft on the main branch')
        }

        Set<VersionLink> directChildren = versionLinkRepositoryUncached.findSourceModels(current.id) ?: [] as Set<VersionLink>
        boolean successorSlotOccupied = directChildren.any { VersionLink link ->
            if (link.versionLinkType != VersionLink.NEW_MODEL_VERSION_OF) return false
            M child = modelRepository.readById(link.multiFacetAwareItemId)
            child != null && !child.finalised && child.modelVersion == null && child.branchName == Model.DEFAULT_BRANCH_NAME
        }
        if (successorSlotOccupied) {
            throw new HttpStatusException(HttpStatus.CONFLICT,
                'A draft main-branch successor already exists; delete it before replaying this operation')
        }

        boolean hasVersionPredecessor = versionLinkRepositoryUncached
            .readAllByMultiFacetAwareItemId(successor.id)
            .any { VersionLink link -> link.versionLinkType == VersionLink.NEW_MODEL_VERSION_OF }
        if (hasVersionPredecessor) {
            throw new HttpStatusException(HttpStatus.CONFLICT, 'The supplied successor Model already has a version predecessor')
        }

        FinaliseData finaliseData = request.finaliseData ?: new FinaliseData()
        if (!finaliseData.version && !finaliseData.versionChangeType) {
            finaliseData.versionChangeType = ModelMembershipService.changed(current, successor) ?
                VersionChangeType.MAJOR : VersionChangeType.MINOR
        }

        if (!current.finalised) finalise(current.id, finaliseData)

        successor.branchName = Model.DEFAULT_BRANCH_NAME
        successor.finalised = false
        successor.dateFinalised = null
        modelRepository.update(successor)

        VersionLink versionLink = new VersionLink(versionLinkType: VersionLink.NEW_MODEL_VERSION_OF)
        versionLink.setTargetModel(current)
        versionLink.setMultiFacetAwareItem(successor)
        versionLinkCacheableRepository.save(versionLink)

        modelRepository.readById(successor.id)
    }

    @Transactional
    M createNewBranchModelVersion(UUID id, @Body @Nullable CreateNewVersionData createNewVersionData) {
        if (!createNewVersionData) {
            createNewVersionData = new CreateNewVersionData()
        }
        M existing = modelRepository.readById(id)
        existing = (M) contentsService.loadWithContent(existing)

        if (existing == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Object not found")
        }

        M copy = createCopyModelWithAssociations(existing, createNewVersionData)
        copy.setAssociations()

        copy.removeIds()
        M savedCopy = (M) contentsService.saveWithContent(copy, accessControlService.getUser(), true)
        //modelContentRepository.saveWithContent(copy)

        final VersionLink versionLink = new VersionLink(versionLinkType: VersionLink.NEW_MODEL_VERSION_OF)
        versionLink.setTargetModel(existing)
        versionLink.setMultiFacetAwareItem(savedCopy)

        versionLinkCacheableRepository.save(versionLink)
        // final List<AdministeredItem> toSave = [] as LinkedList
        // toSave.add(existing)
        // saveVersionLinks(toSave)

        modelRepository.readById(savedCopy.id) as M
    }

    protected M createCopyModelWithAssociations(M existing, CreateNewVersionData createNewVersionData) {
        M copy = modelService.createNewBranchModelVersion(existing, createNewVersionData.branchName)
        copy.setAssociations()
        copy.parent = existing.parent
        updateCreationProperties(copy)
        updateDerivedProperties(copy)

        getReferenceFileFileContent([copy] as Collection<AdministeredItem>)
        copy
    }

    protected M getExistingWithContent(UUID id) {
        M existing = modelRepository.loadWithContent(id)
        existing.setAssociations()
        getReferenceFileFileContent(existing.getAllContents())

        accessControlService.checkRole(Role.EDITOR, existing)
        accessControlService.checkRole(Role.EDITOR, existing.folder)
        existing
    }

    protected ModelCacheableRepository<M> getModelRepository() {
        (ModelCacheableRepository<M>) administeredItemRepository
    }

    protected FolderCacheableRepository getFolderRepository() {
        (FolderCacheableRepository) parentItemRepository
    }

    @NonNull
    AdministeredItemRepository getRepository(AdministeredItem item) {
        administeredItemRepositories.find {it.handles(item.class) || it.handles(item.domainType)}
    }

    HttpResponse<byte[]> exportModel(UUID id, String namespace, String name, @Nullable String version) {
        exportModels(namespace, name, version, [id])
    }

    HttpResponse<byte[]> exportModels(String namespace, String name, @Nullable String version, List<UUID> modelIds) {
        ModelExporterPlugin mauroPlugin = mauroPluginService.getPlugin(ModelExporterPlugin, namespace, name, version)
        PluginService.handlePluginNotFound(mauroPlugin, namespace, name)

        List<Model> existingModels = modelIds.collect {modelId ->
            M model = modelRepository.loadWithContent(modelId)
            model.setAssociations()
            return model
        }

        ExporterUtils.createExportResponse(mauroPlugin, existingModels)
    }

    ListResponse<M> importModel(HttpRequest<?> request, @Part('importFile') @Nullable Publisher<StreamingFileUpload> importFile, String namespace, String name, @Nullable String version) {

        ModelImporterPlugin mauroPlugin = mauroPluginService.getPlugin(ModelImporterPlugin, namespace, name, version)
        PluginService.handlePluginNotFound(mauroPlugin, namespace, name)

        List<ImportParameters> parametersList = importerUtils.readFromStreamingMultipart(request, importFile, mauroPlugin.importParametersClass())
        ImportParameters firstParameters = parametersList.first()

        Folder folder = null
        if (firstParameters.folderId != null) {
            folder = folderRepository.readById(firstParameters.folderId)
            pathRepository.readParentItems(folder)
            accessControlService.checkRole(Role.EDITOR, folder)
        } else if (!(mauroPlugin instanceof FolderImporterPlugin)) {
            // folderId is null and plugin is not a folder import
            ErrorHandler
                .handleErrorOnNullObject(HttpStatus.UNPROCESSABLE_ENTITY, firstParameters.folderId, "Please choose the folder into which the Model/s should be imported.")
        }

        List<M> imported
        long importStart = System.nanoTime()
        try {
            log.debug('Starting model import using plugin [{}] with [{}] parameter set(s)', mauroPlugin.name, parametersList.size())
            imported = (List<M>) mauroPlugin.importModels(parametersList)
            log.debug('Completed model import using plugin [{}] in [{} ms]; imported [{}] model(s)',
                      mauroPlugin.name,
                      (System.nanoTime() - importStart).intdiv(1000000L),
                      imported.size())
        } finally {
            ImporterUtils.cleanupTemporaryFiles(parametersList)
        }

        if(imported && imported.size() == 1) {
            if(firstParameters.modelName) {
                imported.first().label = firstParameters.modelName.trim()
            }
            if(firstParameters.description) {
                imported.first().description = firstParameters.description.trim()
            }
            if(firstParameters.author) {
                imported.first().author = firstParameters.author.trim()
            }
            if(firstParameters.organisation) {
                imported.first().organisation = firstParameters.organisation.trim()
            }
            if((!folder || !folder.getOwner()) || imported.first().finalised || imported.first().modelVersion) { // i.e. We expect the imported model to be its own owner
                if(firstParameters.finalised) {
                    imported.first().finalised = firstParameters.finalised
                }
                if(firstParameters.newBranchName) {
                    imported.first().branchName = firstParameters.newBranchName
                }
            }

        }

        List<M> saved = imported.collect { M imp ->
            imp.folder = folder
            log.info '** about to importWithContentBatched... **'
            //updateCreationProperties(imp)
            imp.setAssociations()
            M savedImported = (M) contentsService.saveWithContent(imp, accessControlService.getUser(), false)
            log.info '** finished saveWithContentBatched **'
            savedImported
        }
        List<M> smallerResponse = saved.collect { model ->
            show(model.id)
        }
        ListResponse.from(smallerResponse)
    }



    ListResponse<M> importModel(@Body MultipartBody body, String namespace, String name, @Nullable String version) {
        throw new Exception("Client version of import model has been called.. hint client MultipartBody ")
    }

    protected void getReferenceFileFileContent(Collection<AdministeredItem> administeredItems) {
        administeredItems.each {
            if (it.referenceFiles) {
                it.referenceFiles.each {referenceFile ->
                    if (!referenceFile.fileContents) {
                        log.debug("Model $it.id has reference files. file: $referenceFile.fileName, filecontents is $referenceFile.fileContents")
                        ReferenceFile retrieved = referenceFileCacheableRepository.findById(referenceFile.id) as ReferenceFile
                        if (!retrieved) {
                            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Not found for item $it.id")
                        }
                        referenceFile.fileContents = retrieved.fileContent()
                    }
                }
            }
        }
    }



    M findCommonAncestorBetweenModels(M leftModel, M rightModel) {

        final M finalisedLeftParent = getFinalisedParent(leftModel)
        final M finalisedRightParent = getFinalisedParent(rightModel)

        if (!finalisedLeftParent) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                                          "MS01. Model [${leftModel.id}] has no finalised parent therefore cannot have a common ancestor with Model " +
                                          "[${rightModel.id}]")
        }

        if (!finalisedRightParent) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                                          "MS02. Model [${rightModel.id}] has no finalised parent therefore cannot have a common ancestor with Model " +
                                          "[${leftModel.id}]")
        }

        final M chosenCommonAncestor = (finalisedLeftParent.modelVersion < finalisedRightParent.modelVersion) ? finalisedLeftParent : finalisedRightParent

        if (!isOnVersionPath(finalisedLeftParent, chosenCommonAncestor) || !isOnVersionPath(finalisedRightParent, chosenCommonAncestor)) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                                          "MS04. Models don't share a common ancestor")
        }

        modelRepository.loadWithContent(chosenCommonAncestor.id)
    }

    M getFinalisedParent(final M model) {
        M currentModel = model

        for (; ;) {
            if (currentModel == null) {
                break
            }
            if (currentModel.finalised && currentModel.modelVersion) {
                return currentModel
            }
            final UUID currentId = currentModel.id
            final UUID sourceModelUUID = versionLinkRepositoryUncached.findTargetModel(currentId)

            if (sourceModelUUID != null) {
                currentModel = modelRepository.findById(sourceModelUUID)
                continue
            }
            break
        }

        return null
    }

    boolean isOnVersionPath(final M modelToFind, final M asAncestorOf) {
        if (asAncestorOf == null) {return false}

        UUID currentId = asAncestorOf.id
        for (; ;) {
            if (currentId == modelToFind.id) {return true}

            final UUID sourceModelUUID = versionLinkRepositoryUncached.findTargetModel(currentId)

            if (sourceModelUUID != null) {
                final boolean sourceModelExists = modelRepository.existsById(sourceModelUUID)
                if (sourceModelExists) {
                    currentId = sourceModelUUID
                    continue
                }
            }
            break
        }
        return false
    }

    ArrayList<Model> populateVersionTree(UUID id, boolean branchesOnly, final Map<UUID, Map<String, Boolean>> flags) {
        if (!modelRepository.existsById(id)) {
            throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Object not found")
        }

        UUID currentId = id

        for (; ;) {
            final UUID sourceModelUUID = versionLinkRepositoryUncached.findTargetModel(currentId)
            if (sourceModelUUID != null) {
                // Check whether it actually exists (it could have been deleted and the trail stops here)
                final boolean rootObjectExists = modelRepository.existsById(sourceModelUUID)
                if (rootObjectExists) {
                    currentId = sourceModelUUID
                    continue
                }
            }
            break
        }

        final Model rootObject = modelRepository.readById(currentId)
        if (rootObject == null) {throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to find root object")}

        final ArrayList<Model> allModels = new ArrayList<>(10)
        allModels.add(rootObject)
        populateByVersionLink(currentId, allModels, flags, branchesOnly)

        return allModels
    }

    private void populateByVersionLink(final UUID targetId, final ArrayList<Model> into, final Map<UUID, Map<String, Boolean>> flags, final boolean branchesOnly) {

        if (targetId == null) {
            return
        }

        Set<VersionLink> versionLinks = versionLinkRepositoryUncached.findSourceModels(targetId)

        if (versionLinks == null || versionLinks.isEmpty()) {
            return
        }

        for (VersionLink childVersion : versionLinks) {
            final UUID sourceModelId = childVersion.multiFacetAwareItemId
            if (sourceModelId == null) {
                continue
            }

            // It's assumed that the 'branchesOnly' flag means: not forks
            if (branchesOnly && childVersion.versionLinkType == VersionLink.NEW_FORK_OF) {
                continue
            }

            if (flags != null) {
                if (childVersion.versionLinkType == VersionLink.NEW_MODEL_VERSION_OF) {
                    flags.put(sourceModelId, ["isNewBranchModelVersion": true])
                } else if (childVersion.versionLinkType == VersionLink.NEW_FORK_OF) {
                    flags.put(sourceModelId, ["isNewFork": true])
                }
            }

            final Model childModel = modelRepository.findById(sourceModelId)

            if (childModel == null) {
                continue
            }

            pathRepository.readParentItems(childModel)

            into.add(childModel)
            populateByVersionLink(sourceModelId, into, flags, branchesOnly)
        }
    }

    Map<String, Map<String, FieldDiff>> flattenDiff(final ObjectDiff objectDiff, final String startingPathNodeString) {
        final Map<String, FieldDiff> mapCreated = new LinkedHashMap<>(50)
        final Map<String, FieldDiff> mapModified = new LinkedHashMap<>(50)
        final Map<String, FieldDiff> mapDeleted = new LinkedHashMap<>(50)

        // Make the assumption that the top level field diffs are modifications
        flattenDiffInto(objectDiff, mapCreated, mapModified, mapDeleted, DIFF_TYPE_MODIFIED, startingPathNodeString)

        final Map<String, Map<String, FieldDiff>> flattened = new HashMap<>(3)
        flattened.put("created", mapCreated)
        flattened.put("modified", mapModified)
        flattened.put("deleted", mapDeleted)

        return flattened
    }

    private static int DIFF_TYPE_CREATED = 0, DIFF_TYPE_MODIFIED = 1, DIFF_TYPE_DELETED = 2

    private static void flattenDiffInto(
        final ObjectDiff objectDiff,
        final Map<String, FieldDiff> mapCreated,
        final Map<String, FieldDiff> mapModified,
        final Map<String, FieldDiff> mapDeleted,
        final int diffType,
        final String startingPathNodeString
                                       ) {

        final Map<String, FieldDiff> intoMap
        if (diffType == DIFF_TYPE_CREATED) {
            intoMap = mapCreated
        } else if (diffType == DIFF_TYPE_MODIFIED) {
            intoMap = mapModified
        } else if (diffType == DIFF_TYPE_DELETED) {
            intoMap = mapDeleted
        } else {
            throw new IllegalArgumentException("diffType")
        }

        //  Deletes must cascade
        for (FieldDiff fieldDiff in objectDiff.diffs) {
            if (fieldDiff instanceof ArrayDiff) {
                final ArrayDiff arrayDiff = (ArrayDiff) fieldDiff

                for (ObjectDiff modification : arrayDiff.modified) {
                    flattenDiffInto(modification, mapCreated, mapModified, mapDeleted, diffType == DIFF_TYPE_DELETED ? DIFF_TYPE_DELETED : DIFF_TYPE_MODIFIED,
                                    startingPathNodeString)
                }
                final Map<String, FieldDiff> intoMapCreation = diffType == DIFF_TYPE_DELETED ? mapDeleted : mapCreated
                for (CollectionDiff creation : arrayDiff.created as List<CollectionDiff>) {
                    flattenDiffIntoMap(creation, fieldDiff, intoMapCreation, startingPathNodeString)
                }
                for (CollectionDiff deletion : arrayDiff.deleted as List<CollectionDiff>) {
                    flattenDiffIntoMap(deletion, fieldDiff, mapDeleted, startingPathNodeString)
                }
            } else {
                flattenDiffIntoMap(fieldDiff, intoMap, startingPathNodeString)
            }
        }
    }

    private static void flattenDiffIntoMap(final FieldDiff fieldDiff, final Map<String, FieldDiff> intoMap, final String startingPathNodeString) {
        final String pathString

        if (fieldDiff.rhsDiffableItem != null) {
            pathString = fieldDiff.rhsDiffableItem.getDiffIdentifier()
        } else if (fieldDiff.lhsDiffableItem != null) {
            pathString = fieldDiff.lhsDiffableItem.getDiffIdentifier()
        } else {
            return
        }

        // Make the path's model identifier the same so paths from different
        // models are comparable
        // Root the path starting from the startingPathNodeString as the context item
        final Path path = new Path(pathString).trimUntil(startingPathNodeString)

        final Path.PathNode firstNode = path.nodes[0]
        firstNode.modelIdentifier = '--------'
        path.updatePathString()

        intoMap.put(path.toString(), fieldDiff)
    }

    private static void flattenDiffIntoMap(final CollectionDiff collectionDiff, final FieldDiff fieldDiff, final Map<String, FieldDiff> intoMap,
                                           final String startingPathNodeString) {
        final String pathString = collectionDiff.diffIdentifier

        // Make the path's model identifier the same so paths from different
        // models are comparable
        // Root the path starting from the startingPathNodeString as the context item

        final Path path
        try {
            path = new Path(pathString).trimUntil(startingPathNodeString)
        }
        catch (IllegalArgumentException iae) {
            iae.printStackTrace()

            log.error(fieldDiff.toString())
            throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, iae.toString())
        }

        final Path.PathNode firstNode = path.nodes[0]
        firstNode.modelIdentifier = '--------'
        path.updatePathString()

        intoMap.put(path.toString(), fieldDiff)
    }

    @Override
    PermissionsDTO permissions(UUID id) {

        M modelToUse = (M) modelRepository.readById(id)

        if (modelToUse == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "Object not found for permissions")
        }

        boolean readableByEveryone = modelToUse.readableByEveryone
        boolean readableByAuthenticatedUsers = modelToUse.readableByAuthenticatedUsers

        // TODO: Perhaps want to use SecurableResourceGroupRoleCacheableRepository to get the
        // list of SecurableResourceGroupRole
        Set<UserGroup> readableByGroups = []
        Set<UserGroup> writeableByGroups = []
        Set<CatalogueUser> readableByUsers = []
        Set<CatalogueUser> writeableByUsers = []

        PermissionsDTO permissions = new PermissionsDTO()
        permissions.readableByEveryone = readableByEveryone
        permissions.readableByAuthenticated = readableByAuthenticatedUsers
        permissions.readableByGroups = readableByGroups
        permissions.writeableByGroups = writeableByGroups
        permissions.readableByUsers = readableByUsers
        permissions.writeableByUsers = writeableByUsers

        return permissions
    }


    protected ModelVersionDTO latestModelVersion(UUID id) {
        final List<Model> allModels = populateVersionTree(id, false, null)

        if (allModels.size() == 0) {
            new ModelVersionDTO(modelVersion: FieldConstants.DEFAULT_MODEL_VERSION)
        }

        ModelVersion highestVersion = null

        for (int m = 0; m < allModels.size(); m++) {
            final Model givenModel = allModels.get(m)
            final ModelVersion modelVersion = givenModel.modelVersion
            if (modelVersion == null) {
                continue
            }

            if (highestVersion == null) {
                highestVersion = modelVersion
                continue
            }

            if (modelVersion > highestVersion) {
                highestVersion = modelVersion
            }
        }

        if (highestVersion == null) {
            log.warn("There are no versioned models for data model :$id")
        }

        return new ModelVersionDTO(modelVersion: highestVersion ?: ModelVersion.from(FieldConstants.DEFAULT_MODEL_VERSION))
    }

    protected ModelVersionedRefDTO latestFinalisedModel(UUID id) {
        final List<Model> allModels = populateVersionTree(id, false, null)

        if (allModels.size() == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "There are no models")
        }

        Model highestVersionModel = null

        for (int m = 0; m < allModels.size(); m++) {
            final Model givenModel = allModels.get(m)
            final ModelVersion modelVersion = givenModel.modelVersion
            if (modelVersion == null) {
                continue
            }

            if (highestVersionModel == null) {
                highestVersionModel = givenModel
                continue
            }

            if (modelVersion > highestVersionModel.modelVersion) {
                highestVersionModel = givenModel
            }
        }

        if (highestVersionModel == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "There are no versioned models")
        }

        return new ModelVersionedRefDTO(highestVersionModel)
    }

    protected M commonAncestor(UUID id, UUID other_model_id) {
        final M left = show(id)
        if (!left) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "No data model found for id [${left.id}]")
        }
        final M right = show(other_model_id)
        if (!right) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "No data model found for id [${right.id}]")
        }

        return findCommonAncestorBetweenModels(left, right)
    }

    protected M currentMainBranch(UUID id) {

        // Like Highlander, there can be only one
        // main/draft version
        // and it downstream

        final List<Model> allModels = populateVersionTree(id, true, null)

        for (int m = allModels.size() - 1; m >= 0; m--) {
            final Model givenModel = allModels.get(m)
            if (givenModel.branchName == Model.DEFAULT_BRANCH_NAME && !givenModel.finalised) {
                return givenModel as M
            }
        }

        throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "There is no main draft model")
    }

    protected List<ModelVersionedRefDTO> simpleModelVersionTree(UUID id, @Nullable Boolean branchesOnly) {

        branchesOnly = branchesOnly ?: false

        final List<Model> allModels = populateVersionTree(id, branchesOnly, null)

        // Create object DTOs

        final ArrayList<ModelVersionedRefDTO> simpleModelVersionTreeList = new ArrayList<>(allModels.size())

        allModels.forEach {Model model ->

            if (!branchesOnly || !model.finalised) {
                simpleModelVersionTreeList.add(new ModelVersionedRefDTO(model))
            }
        }

        simpleModelVersionTreeList
    }

    protected List<ModelVersionedWithTargetsRefDTO> modelVersionTree(UUID id) {

        final Map<UUID, Map<String, Boolean>> flags = [:]
        final List<Model> allModels = populateVersionTree(id, false, flags)

        // Create object DTOs

        final ArrayList<ModelVersionedWithTargetsRefDTO> modelVersionTreeList = new ArrayList<>(allModels.size())

        for (Model model : allModels) {
            final ModelVersionedWithTargetsRefDTO modelVersionedWithTargetsRefDTO = new ModelVersionedWithTargetsRefDTO(model)

            // Have any flags been set during recursion?
            final Map<String, Boolean> modelFlags = flags.get(modelVersionedWithTargetsRefDTO.id)

            if (modelFlags != null) {
                Boolean isNewBranchModelVersion = modelFlags.get("isNewBranchModelVersion")
                Boolean isNewFork = modelFlags.get("isNewFork")

                if (isNewBranchModelVersion != null && isNewBranchModelVersion) {
                    modelVersionedWithTargetsRefDTO.isNewBranchModelVersion = true
                } else if (isNewFork != null && isNewFork) {
                    modelVersionedWithTargetsRefDTO.isNewFork = true
                }
            }

            modelVersionTreeList.add(modelVersionedWithTargetsRefDTO)
        }

        // Create links between them
        for (Model model : allModels) {

            final ModelVersionedWithTargetsRefDTO modelVersionedWithTargetsRefDTO = modelVersionTreeList.find {it.id == model.id}

            // Add in sources

            if (model.versionLinks != null && !model.versionLinks.isEmpty()) {
                for (VersionLink childVersion : model.versionLinks) {
                    final UUID targetModelId = childVersion.targetModelId
                    if (targetModelId == null) {
                        continue
                    }

                    final ModelVersionedWithTargetsRefDTO targetModelVersionedWithTargetsRefDTO = modelVersionTreeList.find {it.id == targetModelId}

                    final VersionLinkTargetDTO versionLinkTargetDTO = new VersionLinkTargetDTO(id: modelVersionedWithTargetsRefDTO.id, description: childVersion.description)

                    targetModelVersionedWithTargetsRefDTO.targets.add(versionLinkTargetDTO)
                }
            }
        }

        modelVersionTreeList
    }

    protected MergeDiffDTO mergeDiff(@NonNull UUID id, @NonNull UUID otherId) {
        final M dataModelOne = modelRepository.loadWithContent(id)
        ErrorHandler.handleErrorOnNullObject(HttpStatus.NOT_FOUND, dataModelOne, "item with $id not found")

        final M dataModelTwo = modelRepository.loadWithContent(otherId)
        ErrorHandler.handleErrorOnNullObject(HttpStatus.NOT_FOUND, dataModelTwo, "item with $otherId not found")

        accessControlService.checkRole(Role.READER, dataModelOne)
        accessControlService.checkRole(Role.READER, dataModelTwo)

        // The model to merge into must not be finalised
        if (dataModelTwo.finalised) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "MS03 The target model must not be finalised")
        }

        final M commonAncestor = findCommonAncestorBetweenModels(dataModelOne, dataModelTwo)

        dataModelOne.setAssociations()
        dataModelTwo.setAssociations()
        commonAncestor.setAssociations()

        connectFacets(commonAncestor)
        connectFacets(dataModelOne)
        connectFacets(dataModelTwo)

        pathRepository.readParentItems(dataModelOne)
        dataModelOne.updatePath()

        pathRepository.readParentItems(dataModelTwo)
        dataModelTwo.updatePath()

        // For a merge, there are two diffs between the common ancestor and model being merged

        final ObjectDiff objectDiffOne = commonAncestor.diff(dataModelOne)
        final ObjectDiff objectDiffTwo = commonAncestor.diff(dataModelTwo)

        // Remove branchName differences since these are merges of branches
        for (ObjectDiff objectDiff : ([objectDiffOne, objectDiffTwo] as List<ObjectDiff>)) {
            final ArrayList<FieldDiff> diffsToRemove = new ArrayList<>(2)
            for (fieldDiff in objectDiff.diffs) {
                if (fieldDiff.name == 'branchName') {
                    diffsToRemove.add(fieldDiff)
                }
            }
            objectDiff.diffs.removeAll(diffsToRemove)
        }

        // recurse down through each diff and create a map of Path-> FieldDiff

        Map<String, Map<String, FieldDiff>> flattenedDiffOne = flattenDiff(objectDiffOne, dataModelOne.pathNodeString)
        Map<String, Map<String, FieldDiff>> flattenedDiffTwo = flattenDiff(objectDiffTwo, dataModelTwo.pathNodeString)

        // Collate the set of all paths used as keys

        final Map<String, FieldDiff> flattenedDiffOneCreated = flattenedDiffOne.get('created')
        final Map<String, FieldDiff> flattenedDiffOneModified = flattenedDiffOne.get('modified')
        final Map<String, FieldDiff> flattenedDiffOneDeleted = flattenedDiffOne.get('deleted')

        final Map<String, FieldDiff> flattenedDiffTwoCreated = flattenedDiffTwo.get('created')
        final Map<String, FieldDiff> flattenedDiffTwoModified = flattenedDiffTwo.get('modified')
        final Map<String, FieldDiff> flattenedDiffTwoDeleted = flattenedDiffTwo.get('deleted')

        // Remove changes from the common ancestor that are common to both models

        flattenedDiffTwoCreated.keySet().forEach {
            flattenedDiffOneCreated.remove(it)
        }

        flattenedDiffTwoDeleted.keySet().forEach {
            flattenedDiffOneDeleted.remove(it)
        }

        // Remove any 'creations' that are already in the target model

        flattenedDiffOneCreated.keySet().forEach {
            flattenedDiffTwoCreated.remove(it)
        }

        final List<Map<String, FieldDiff>> flattenedDiffOneMapList = [flattenedDiffOneCreated, flattenedDiffOneModified, flattenedDiffOneDeleted]
        final List<Map<String, FieldDiff>> flattenedDiffTwoMapList = [flattenedDiffTwoCreated, flattenedDiffTwoModified, flattenedDiffTwoDeleted]

        final Set<String> allPaths = [] as LinkedHashSet
        for (Map<String, FieldDiff> pathToFieldDiff : flattenedDiffOneMapList + flattenedDiffTwoMapList) {
            final Set keys = pathToFieldDiff.keySet()
            allPaths.addAll(keys)
        }

        List<Path.PathNode> pathNodes = []

        AdministeredItem node = dataModelOne
        pathNodes.add(0, new Path.PathNode(prefix: node.pathPrefix, identifier: node.pathIdentifier, modelIdentifier: node.pathModelIdentifier))

        final Path path = new Path(pathNodes)
        final String sourcePath = path.toString()

        final List<MergeFieldDiffDTO> diffs = []
        final MergeDiffDTO mergeDiffDTO = new MergeDiffDTO(sourceId: dataModelOne.id, targetId: dataModelTwo.id, path: sourcePath, label: dataModelOne.label, diffs: diffs)

        // With ancestor = common ancestor, one = source of merge, two = target of merge
        // The conflicts are detected like this:

        // 1. Deletion conflict rules
        // deletions are a conflict when a deletion from one is not matched by a deletion in two
        // All descendant paths must be flagged too

        // 2. Modification conflict rules
        // for each key, compare what needs to be done to merge
        // modifications are only in conflict when the value of the ancestor, branch one, branch two all have
        // different values e.g. there are 3 distinct values
        // For each distinct path, look up the value held in each of the three places and add it to a set
        // if the set has 3 values, there is a conflict, otherwise it a simple change

        final String targetPrefix = dataModelTwo.pathPrefix
        final String targetPathIdentifier = dataModelTwo.pathIdentifier
        final String targetPathModelIdentifier = dataModelTwo.pathModelIdentifier

        // Deletion conflicts
        // For all deletions in one, find all descendants are not deleted in two

        final String[] flattenedDiffOneDeletedPaths = flattenedDiffOneDeleted.keySet().toArray(new String[0])
        final String[] flattenedDiffTwoDeletedPaths = flattenedDiffTwoDeleted.keySet().toArray(new String[0])
        final String[] flattenedDiffTwoCreatedPaths = flattenedDiffTwoCreated.keySet().toArray(new String[0])
        final String[] flattenedDiffTwoModifiedPaths = flattenedDiffTwoModified.keySet().toArray(new String[0])

        List<String> haveDeleted = []
        for (String deletionInOne : flattenedDiffOneDeletedPaths) {
            boolean deletedAsWell = false
            for (String deletionInTwo : flattenedDiffTwoDeletedPaths) {
                if (deletionInOne == deletionInTwo) {
                    deletedAsWell = true
                    break
                }
            }

            if (!deletedAsWell) {

                // Deletion / existence conflict

                if (!haveDeleted.contains(deletionInOne)) {

                    allPaths.remove(deletionInOne)

                    final FieldDiff conflictingFieldDiff = flattenedDiffOneDeleted.get(deletionInOne)
                    final String fieldName = conflictingFieldDiff.name

                    Path ancestorBasedPath = new Path(deletionInOne)
                    ancestorBasedPath.nodes.get(0).tap {
                        prefix = targetPrefix
                        identifier = targetPathIdentifier
                        modelIdentifier = targetPathModelIdentifier
                    }
                    ancestorBasedPath = new Path(ancestorBasedPath.nodes)

                    final MergeFieldDiffDTO mergeFieldDiffDTO = new MergeFieldDiffDTO(fieldName: fieldName, sourceValue: null, targetValue: null,
                                                                                      commonAncestorValue: null, isMergeConflict: false, _type: "deletion",
                                                                                      path: ancestorBasedPath)
                    diffs.add(mergeFieldDiffDTO)
                }

                // Find descendants that would be deleted
                for (String otherDeletionInOne : flattenedDiffOneDeletedPaths) {
                    if (otherDeletionInOne.startsWith(deletionInOne + '|') && otherDeletionInOne != deletionInOne) {

                        final FieldDiff conflictingFieldDiff = flattenedDiffOneDeleted.get(otherDeletionInOne)
                        final String fieldName = conflictingFieldDiff.name

                        String descendantFragment = otherDeletionInOne.substring(deletionInOne.length())

                        StringTokenizer st = new StringTokenizer(descendantFragment, '|')
                        String descendantPath = deletionInOne
                        while (st.hasMoreTokens()) {

                            descendantPath += '|' + st.nextToken()

                            // Done it already
                            if (haveDeleted.contains(descendantPath)) {
                                continue
                            }
                            // Will be done later
                            if (st.hasMoreTokens() && allPaths.contains(descendantPath)) {
                                continue
                            }

                            allPaths.remove(descendantPath)
                            haveDeleted.add(descendantPath)

                            Path ancestorBasedPath = new Path(descendantPath)
                            ancestorBasedPath.nodes.get(0).tap {
                                prefix = targetPrefix
                                identifier = targetPathIdentifier
                                modelIdentifier = targetPathModelIdentifier
                            }
                            ancestorBasedPath = new Path(ancestorBasedPath.nodes)

                            final MergeFieldDiffDTO mergeFieldDiffDTO = new MergeFieldDiffDTO(fieldName: fieldName, sourceValue: null, targetValue: null,
                                                                                              commonAncestorValue: null, isMergeConflict: false, _type: "deletion",
                                                                                              path: ancestorBasedPath)
                            diffs.add(mergeFieldDiffDTO)
                        }
                    }
                }
                for (String modificationInTwo : flattenedDiffTwoModifiedPaths) {
                    if (modificationInTwo.startsWith(deletionInOne + '|')) {

                        final FieldDiff conflictingFieldDiff = flattenedDiffTwoModified.get(modificationInTwo)
                        final String fieldName = conflictingFieldDiff.name

                        String descendantFragment = modificationInTwo.substring(deletionInOne.length())

                        StringTokenizer st = new StringTokenizer(descendantFragment, '|')
                        String descendantPath = deletionInOne
                        while (st.hasMoreTokens()) {

                            descendantPath += '|' + st.nextToken()

                            // Done it already
                            if (haveDeleted.contains(descendantPath)) {
                                continue
                            }
                            // Will be done later
                            if (st.hasMoreTokens() && allPaths.contains(descendantPath)) {
                                continue
                            }

                            allPaths.remove(descendantPath)
                            haveDeleted.add(descendantPath)

                            Path ancestorBasedPath = new Path(descendantPath)
                            ancestorBasedPath.nodes.get(0).tap {
                                prefix = targetPrefix
                                identifier = targetPathIdentifier
                                modelIdentifier = targetPathModelIdentifier
                            }
                            ancestorBasedPath = new Path(ancestorBasedPath.nodes)

                            final MergeFieldDiffDTO mergeFieldDiffDTO = new MergeFieldDiffDTO(fieldName: fieldName, sourceValue: null, targetValue: null,
                                                                                              commonAncestorValue: null, isMergeConflict: false, _type: "deletion",
                                                                                              path: ancestorBasedPath)
                            diffs.add(mergeFieldDiffDTO)
                        }
                    }
                }
                for (String creationInTwo : flattenedDiffTwoCreatedPaths) {
                    if (creationInTwo.startsWith(deletionInOne + '|')) {

                        final FieldDiff conflictingFieldDiff = flattenedDiffTwoCreated.get(creationInTwo)
                        final String fieldName = conflictingFieldDiff.name

                        String descendantFragment = creationInTwo.substring(deletionInOne.length())

                        StringTokenizer st = new StringTokenizer(descendantFragment, '|')
                        String descendantPath = deletionInOne
                        while (st.hasMoreTokens()) {

                            descendantPath += '|' + st.nextToken()

                            // Done it already
                            if (haveDeleted.contains(descendantPath)) {
                                continue
                            }
                            // Will be done later
                            if (st.hasMoreTokens() && allPaths.contains(descendantPath)) {
                                continue
                            }

                            allPaths.remove(descendantPath)
                            haveDeleted.add(descendantPath)

                            Path ancestorBasedPath = new Path(descendantPath)
                            ancestorBasedPath.nodes.get(0).tap {
                                prefix = targetPrefix
                                identifier = targetPathIdentifier
                                modelIdentifier = targetPathModelIdentifier
                            }
                            ancestorBasedPath = new Path(ancestorBasedPath.nodes)

                            final MergeFieldDiffDTO mergeFieldDiffDTO = new MergeFieldDiffDTO(fieldName: fieldName, sourceValue: null, targetValue: null,
                                                                                              commonAncestorValue: null, isMergeConflict: false, _type: "deletion",
                                                                                              path: ancestorBasedPath)
                            diffs.add(mergeFieldDiffDTO)
                        }
                    }
                }
            }
        }

        // Changes
        for (String key : allPaths) {
            FieldDiff fieldDiffOne = null
            String _type = 'modification'

            lookingInOne:
            for (Map<String, FieldDiff> pathToFieldDiff : flattenedDiffOneMapList) {
                final FieldDiff foundFieldDiff = pathToFieldDiff.get(key)
                if (foundFieldDiff != null) {
                    fieldDiffOne = foundFieldDiff
                    if (pathToFieldDiff == flattenedDiffOneCreated) {
                        _type = 'creation'
                    } else if (pathToFieldDiff == flattenedDiffOneDeleted) {
                        _type = 'deletion'
                    }
                    break lookingInOne
                }
            }

            FieldDiff fieldDiffTwo = null
            lookingInTwo:
            for (Map<String, FieldDiff> pathToFieldDiff : flattenedDiffTwoMapList) {
                final FieldDiff foundFieldDiff = pathToFieldDiff.get(key)
                if (foundFieldDiff != null) {
                    fieldDiffTwo = foundFieldDiff
                    break lookingInTwo
                }
            }

            // Find the common ancestor version
            // In the FieldDiff lhs is the value object from the commonAncestor, rhs is a branch

            final Object fieldOneValue, fieldTwoValue, ancestorValue
            final String fieldName

            // Establish the ancestorValue first, since it is the backstop value

            if (fieldDiffOne != null) {
                ancestorValue = fieldDiffOne.left
                fieldName = fieldDiffOne.name
            } else if (fieldDiffTwo != null) {
                ancestorValue = fieldDiffTwo.left
                fieldName = fieldDiffTwo.name
            } else {
                ancestorValue = null
                fieldName = null
            }

            // If there is a change, record the value
            // or else it is the same as the ancestor value

            if (fieldDiffOne != null) {
                fieldOneValue = fieldDiffOne.right
            } else {
                fieldOneValue = ancestorValue
            }

            if (fieldDiffTwo != null) {
                fieldTwoValue = fieldDiffTwo.right
            } else {
                fieldTwoValue = ancestorValue
            }

            // Changes to do with versioning itself are not wanted here
            if (fieldName == 'finalised' || fieldName == 'dateFinalised' || fieldName == 'pathModelIdentifier' || fieldName == 'modelVersionTag') {
                continue
            }

            // If a fieldValueOne or fieldValueTwo value do not exist and the ancestor value does, they are
            // no different from the ancestor value
            final HashSet<Object> values = [fieldOneValue, fieldTwoValue, ancestorValue]

            final boolean isMergeConflict = values.size() == 3

            // Because the target branch is branch two, we are only interested in
            // changes or conflicts coming from the source branch (branch one)
            // anything that is not a conflict from branch two is a no-op
            //                 | ---------------(Branch Two)-->
            //  (ancestor) --> | ---(Branch One)----^
            // The diffs are replayed from the common ancestor, on top of the target branch, so paths must be in terms of the target branch
            // There's a side effect of changing a label: paths change

            if (!isMergeConflict && fieldDiffOne == null) {
                continue
            }

            // Is it actually a change in the target?
            if (fieldOneValue != null && fieldTwoValue != null && fieldOneValue == fieldTwoValue) {
                continue
            }

            Path ancestorBasedPath = new Path(key)
            ancestorBasedPath.nodes.get(0).tap {
                prefix = targetPrefix
                identifier = targetPathIdentifier
                modelIdentifier = targetPathModelIdentifier
            }
            ancestorBasedPath = new Path(ancestorBasedPath.nodes)

            final MergeFieldDiffDTO mergeFieldDiffDTO = new MergeFieldDiffDTO(fieldName: fieldName, sourceValue: fieldOneValue, targetValue: fieldTwoValue,
                                                                              commonAncestorValue: ancestorValue, isMergeConflict: isMergeConflict, _type: _type,
                                                                              path: ancestorBasedPath)

            diffs.add(mergeFieldDiffDTO)
        }
        return mergeDiffDTO
    }

    @ExecuteOn(TaskExecutors.BLOCKING)
    protected M mergeInto(@NonNull UUID id, @NonNull UUID otherId, @Body @Nullable MergeIntoDTO mergeIntoDTO) {
        if (mergeIntoDTO.patch.sourceId != id) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Source model id passed in request body does not match source model id in URI.')
        }
        if (mergeIntoDTO.patch.targetId != otherId) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Target model id passed in request body does not match target model id in URI.')
        }

        M sourceModel = modelRepository.loadWithContent(id)
        if (sourceModel == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, id.toString())
        }

        M targetModel = modelRepository.loadWithContent(otherId)
        if (targetModel == null) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, targetModel.toString())
        }

        // The model to merge into must not be finalised
        if (targetModel.finalised) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "MS03 The target model must not be finalised")
        }

        accessControlService.checkRole(Role.READER, sourceModel)
        accessControlService.checkRole(Role.EDITOR, targetModel)

        // Do merge here
        // SEE: grails ModelService.mergeObjectPatchDataIntoModel

        final ObjectPatchDataDTO objectPatchDataDTO = mergeIntoDTO.patch

        if (objectPatchDataDTO.patches == null || objectPatchDataDTO.patches.size() == 0) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'No patch data to merge into ' + targetModel.id)
        }

        final String changeNotice = mergeIntoDTO.changeNotice

        final Map<UUID, Boolean> addedChangeNotice = [:]

        if (changeNotice) {
            // add change notice edit for current user
            editController.createEdit(targetModel, EditType.CHANGENOTICE, changeNotice)
            addedChangeNotice.put(targetModel.id, true)
        }

        List<FieldPatchDataDTO> sortedFieldPatchDataForMerging = getSortedFieldPatchDataForMerging(objectPatchDataDTO)

        sortedFieldPatchDataForMerging.each {fieldPatch ->
            switch (fieldPatch._type) {
                case 'creation':
                    return processCreationPatchIntoModel(fieldPatch, targetModel, sourceModel, changeNotice, addedChangeNotice)
                case 'deletion':
                    return
                case 'modification':
                    return processModificationPatchIntoModel(fieldPatch, targetModel, sourceModel, changeNotice, addedChangeNotice)
                default:
                    log.error('Unknown field patch type ' + fieldPatch._type)
            }
        }

        List<FieldPatchDataDTO> sortedFieldPatchDataForMergingDeletion = getSortedFieldPatchDataForMergingDeletion(objectPatchDataDTO)

        sortedFieldPatchDataForMergingDeletion.reverse().each {fieldPatch ->
            switch (fieldPatch._type) {
                case 'deletion':
                    return processDeletionPatchIntoModel(fieldPatch, targetModel, sourceModel, changeNotice, addedChangeNotice)
            }
        }

        if (mergeIntoDTO.deleteBranch) {

            // TODO:
            // Check permissions
            // delete the model
        }

        M alreadySavedTargetModel = administeredItemRepository.readById(targetModel.id)
        if(alreadySavedTargetModel.version <= targetModel.version) { // If saving the parent above didn't already save this one.
            administeredItemRepository.update(targetModel)
        }

        // return a smaller subset of the target model
        return administeredItemRepository.readById(targetModel.id)

    }

    List<FieldPatchDataDTO> getSortedFieldPatchDataForMerging(ObjectPatchDataDTO objectPatchData) {
        /*
          We have to process modifications in after everything else incase the modifications require something to have been created
          Process creations before deletions, that way any deletions will automatically take care of any links to potentially created objects
           */
        objectPatchData.patches.sort {l, r ->
            if (l._type == r._type) {return 0}
            return l <=> r
        }
    }

    List<FieldPatchDataDTO> getSortedFieldPatchDataForMergingDeletion(ObjectPatchDataDTO objectPatchData) {
        /*
            We process leaves first and delete towards the root
         */
        objectPatchData.patches.sort {l, r ->
            return l.path.toString() <=> r.path.toString()
        }
    }

    void processCreationPatchIntoModel(FieldPatchDataDTO creationPatch, M targetModel, M sourceModel, final String changeNotice, final Map<UUID, Boolean> addedChangeNotice) {

        // Check whether the target path already exists - it is possible that it has been created by re-referencing during creation
        // of reference types, and that would not be an error
        try {
            AdministeredItem checkForExistenceAdministeredItemTarget = pathRepository.findResourcesByPathFromRootResource(targetModel, creationPatch.path)
            if (checkForExistenceAdministeredItemTarget != null) {
                // no op
                return
            }
        }
        catch (Exception ignored) {
            throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create path for ${creationPatch.path}")
        }

        // Find the Item referenced by the creationPatch in the source model
        // and the parent item to create it in, in the target model using their paths

        // findResourcesByPathFromRootResource throws an exception if the path is not found
        // The source path
        final AdministeredItem administeredItemSource = getWithContents(pathRepository.findResourcesByPathFromRootResource(sourceModel, creationPatch.path))

        // The target parent path
        AdministeredItem administeredItemTargetParent

        try {
            administeredItemTargetParent = pathRepository.findResourcesByPathFromRootResource(targetModel, creationPatch.path.parent)

            if (administeredItemTargetParent == null) {
                processCreationPatchIntoModel(creationPatch.getParentPathPatch(), targetModel, sourceModel, changeNotice, addedChangeNotice)
                // The target's parent should have been created by this point, if not this will throw an error
                try {
                    administeredItemTargetParent = pathRepository.findResourcesByPathFromRootResource(targetModel, creationPatch.path.parent)
                }
                catch (Exception ignoredAgain) {
                    throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create path for ${creationPatch.path}")
                }
                if (administeredItemTargetParent == null) {
                    throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create path for ${creationPatch.path}")
                }
            }
        }
        catch (Exception ignored) {
            throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create path for ${creationPatch.path}")
        }

        // Make a copy of the AdministeredItem from the source, then attach the copy to the target parent

        IdentityHashMap<Item, Item> replacements = new IdentityHashMap<>(4096)

        // If there is a parent, don't clone it, reference it
        if (administeredItemSource.parent != null) {
            replacements.put(administeredItemSource.parent, administeredItemTargetParent)
        }

        final AdministeredItem clonedAdministeredItem = administeredItemSource.deepClone(replacements) as AdministeredItem

        // reset any properties to do with versioning or branches etc and, of course, the Id as it will
        // need a new one

        if (clonedAdministeredItem instanceof Model) {
            final Model clonedAdministeredItemAsModel = (Model) clonedAdministeredItem

            clonedAdministeredItemAsModel.finalised = false
            clonedAdministeredItemAsModel.dateFinalised = null
            clonedAdministeredItemAsModel.modelVersion = null
            clonedAdministeredItemAsModel.modelVersionTag = null
            clonedAdministeredItemAsModel.branchName = sourceModel.branchName
            clonedAdministeredItemAsModel.versionLinks = []
        }

        clonedAdministeredItem.updateCreationProperties()
        clonedAdministeredItem.catalogueUser = accessControlService.getUser()
        clonedAdministeredItem.parent = administeredItemTargetParent

        // Make an initial save here, so that child items may have something to reference as a parent

        pathRepository.readParentItems(clonedAdministeredItem)
        clonedAdministeredItem.updatePath()
        clonedAdministeredItem.updateBreadcrumbs()
        AdministeredItemRepository simpleRepositoryToUse = pathRepository.getRepository(clonedAdministeredItem)

        final AdministeredItem savedClonedAdministeredItem
        if(clonedAdministeredItem instanceof CodeSet) {
            Set<Term> oldTerms = [] as Set
            oldTerms.addAll(clonedAdministeredItem.terms)
            clonedAdministeredItem.terms = [] as Set
            savedClonedAdministeredItem = simpleRepositoryToUse.save(clonedAdministeredItem) as CodeSet
            clonedAdministeredItem.terms.addAll(oldTerms)
        } else {
            savedClonedAdministeredItem = (AdministeredItem) simpleRepositoryToUse.save(clonedAdministeredItem)
        }

        /*
         Is this clonedAdministeredItem referencing something within the scope of its own 'versionable' (Versioned folder, Data model)?
         If so, it must reference an equivalent in the target model rather than the reference it has to a source item

         These kinds of things that reference other things must implement ItemReferencer.

         E.g.
         DataType references -> Model, DataClass
         SemanticLink relations
         CodeSet
         VersionLink
         DataClasses can extend other classes

         */

        if (savedClonedAdministeredItem instanceof ItemReferencer) {

            // This works by asking ItemReferencer for the list of items that it references
            // Using the path, ask whether the item being referenced is within the scope
            // of what is being merged
            // If so, clone those and ask the ItemReferencer to update its references to the
            // cloned ones
            ItemReferencer itemReferencer = (ItemReferencer) savedClonedAdministeredItem
            List<ItemReference> referencedItems = itemReferencer.retrieveItemReferences()

            // Resolve these to a list of paths
            Map<Path, ItemReference> pathsToReferencedItems = pathRepository.resolveItemReferences(referencedItems)

            // Are any of these paths inside the source model?
            final IdentityHashMap<Item, Item> toReplace = new IdentityHashMap<>(pathsToReferencedItems.size())
            final HashMap<UUID, Item> toReplaceById = new HashMap<>(pathsToReferencedItems.size())
            pathsToReferencedItems.each {pathToReferencedItem, itemReference ->

                Path pathToReferencedItemFromSource = pathToReferencedItem.trimUntil(sourceModel.pathNodeString)

                // This is the source item if found
                Item item = pathToReferencedItem.findNodeItem(sourceModel.id)

                if (item != null) {

                    // Yes, this reference is the source model
                    // It is in the target model?

                    Path pathToReferencedItemFromTarget = pathToReferencedItem.trimUntil(targetModel.pathNodeString)

                    AdministeredItem targetToReferencedItem
                    try {
                        targetToReferencedItem = pathRepository.findResourcesByPathFromRootResource(targetModel, pathToReferencedItemFromTarget)

                        if (targetToReferencedItem == null) {
                            // No? Needs to be created then
                            processCreationPatchIntoModel(new FieldPatchDataDTO(path: pathToReferencedItemFromSource, _type: creationPatch._type), targetModel,
                                                          sourceModel, changeNotice, addedChangeNotice)
                            try {
                                targetToReferencedItem = pathRepository.findResourcesByPathFromRootResource(targetModel, pathToReferencedItemFromTarget)
                            }
                            catch (Exception ignoredOnceMore) {
                                ignoredOnceMore.printStackTrace()
                                throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create path for ${pathToReferencedItemFromTarget}")
                            }
                            if (targetToReferencedItem == null) {
                                throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create path for ${pathToReferencedItemFromTarget}")
                            }
                        }
                    }
                    catch (Exception ignored) {
                        ignored.printStackTrace()
                        throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create path for ${pathToReferencedItemFromTarget}")
                    }

                    // Resolve the source item from the path so it can be swapped out
                    AdministeredItem sourceOfReferencedItem

                    try {
                        sourceOfReferencedItem = pathRepository.findResourcesByPathFromRootResource(sourceModel, pathToReferencedItemFromSource)
                        if (sourceOfReferencedItem == null) {
                            throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to find path for ${pathToReferencedItemFromSource}")
                        }
                    }
                    catch (Exception ignored) {
                        throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to find path for ${pathToReferencedItemFromSource}")
                    }

                    // Record a map of the ItemReferences the ItemReferencer will need to update to use the new reference
                    if(itemReference.theItem) {
                        toReplace.put(itemReference.theItem, targetToReferencedItem)
                    } else {
                        toReplace.put(targetToReferencedItem, targetToReferencedItem)
                    }
                    toReplaceById.put(itemReference.itemId, targetToReferencedItem)
                }
            }

            // Ask the ItemReferencer to update to use the cloned items
            // Map<UUID, Item> toReplaceById =
            //    toReplace.collectEntries {source, target ->
            //        [source.id, target]
            //    }
                //toReplace.values().collectEntries { value -> [value.id, value]}
            itemReferencer.replaceItemReferencesByIdentity(toReplace, toReplaceById)
            // Then for each item, call update

            toReplace.values().forEach {Item replacedItem ->

                if (replacedItem instanceof AdministeredItem) {
                    AdministeredItem replacedItemAdministeredItem = (AdministeredItem) replacedItem
                    AdministeredItem alreadySavedAdministeredItem = getAdministeredItemRepository(replacedItem.domainType).repository.readById(replacedItemAdministeredItem.id) as AdministeredItem
                    if(alreadySavedAdministeredItem.version <= replacedItemAdministeredItem.version) { // If saving the parent above didn't already save this one.
                        getAdministeredItemRepository(replacedItem.domainType).update(replacedItemAdministeredItem)
                    }
                }
            }
            getAdministeredItemRepository(savedClonedAdministeredItem.domainType).update(savedClonedAdministeredItem)
        }

        // Record edits
        // Put a change notice once up front for all local changes
        if (changeNotice && !addedChangeNotice.get(administeredItemTargetParent.id)) {
            editController.createEdit(administeredItemTargetParent, EditType.CHANGENOTICE, changeNotice)
            addedChangeNotice.put(administeredItemTargetParent.id, true)
        }
        // Record the change locally and globally
        String mergeEditDescription = "Item '$creationPatch.path' created in '$targetModel.label\$$targetModel.branchName'"
        editController.createEdit(administeredItemTargetParent, EditType.MERGE, mergeEditDescription)
        editController.createEdit(targetModel, EditType.MERGE, mergeEditDescription)
    }

    void processDeletionPatchIntoModel(FieldPatchDataDTO deletionPatch, M targetModel, M sourceModel, final String changeNotice, final Map<UUID, Boolean> addedChangeNotice) {

        // Find the Item in the target model

        final AdministeredItem administeredItem

        try {
            administeredItem = pathRepository.findResourcesByPathFromRootResource(targetModel, deletionPatch.path)
            if (administeredItem == null) {
                // Doesn't exist. That's ok because we don't want it to exist
                return
            }
        }
        catch (Exception findingResource) {
            throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to find path for ${deletionPatch.path}")
        }

        String itemRemovedLabel = administeredItem.label ?: "No label"
        String mergeEditSuffix = itemRemovedLabel ?: administeredItem.domainType ?: ""

        // Delete the item
        // Use the deletes from controllers where possible


        deleteAdministeredItem(administeredItem)

        // Record edits

        AdministeredItem parent = administeredItem.parent

        // Put a change notice once up front for all local changes
        if (changeNotice && parent != null && !addedChangeNotice.get(parent.id)) {
            editController.createEdit(parent, EditType.CHANGENOTICE, changeNotice)
            addedChangeNotice.put(parent.id, true)
        }
        // Record the change locally and globally
        String mergeEditDescription = "Item removed from '$sourceModel.label\$$sourceModel.branchName' - $mergeEditSuffix"
        if (parent != null) {
            editController.createEdit(parent, EditType.MERGE, mergeEditDescription)
        }
        editController.createEdit(targetModel, EditType.MERGE, mergeEditDescription)
    }

    void processModificationPatchIntoModel(FieldPatchDataDTO modificationPatch, M targetModel, M sourceModel, final String changeNotice,
                                           final Map<UUID, Boolean> addedChangeNotice) {

        // Find the Item in the target model

        // This throws an exception if the path is not found
        // The source path
        final AdministeredItem administeredItemSource = pathRepository.findResourcesByPathFromRootResource(sourceModel, modificationPatch.path)
        // The target path
        final AdministeredItem administeredItemTarget = pathRepository.findResourcesByPathFromRootResource(targetModel, modificationPatch.path)

        final String fieldNameToModify = modificationPatch.fieldName

        if (
            administeredItemSource[fieldNameToModify] instanceof Number ||
            administeredItemSource[fieldNameToModify] instanceof String ||
            administeredItemSource[fieldNameToModify] instanceof Boolean ||
            administeredItemSource[fieldNameToModify].getClass().isEnum()
        ) {
            administeredItemTarget[fieldNameToModify] = administeredItemSource[fieldNameToModify]
        } else if (administeredItemSource[fieldNameToModify].getClass().getMethod("clone")) {
            try {
                Method method = administeredItemSource[fieldNameToModify].getClass().getMethod("clone")
                administeredItemTarget[fieldNameToModify] = method.invoke(administeredItemSource[fieldNameToModify])
            } catch (Exception e) {
                administeredItemTarget[fieldNameToModify] = administeredItemSource[fieldNameToModify]
            }
        } else {
            administeredItemTarget[fieldNameToModify] = administeredItemSource[fieldNameToModify]
        }

        if (changeNotice && !addedChangeNotice.get(administeredItemTarget.id)) {
            editController.createEdit(administeredItemTarget, EditType.CHANGENOTICE, changeNotice)
            addedChangeNotice.put(administeredItemTarget.id, true)
        }
        // Record the change locally and globally
        String mergeEditDescription = "Item modified in '$targetModel.label\$$targetModel.branchName'"

        editController.createEdit(administeredItemTarget, EditType.MERGE, mergeEditDescription)
        editController.createEdit(targetModel, EditType.MERGE, mergeEditDescription)

        AdministeredItemRepository specificAdministeredItemRepository = pathRepository.getRepository(administeredItemTarget)

        specificAdministeredItemRepository.update(administeredItemTarget)
    }

    AdministeredItem getWithContents(AdministeredItem item) {
        AdministeredItemRepository specificAdministeredItemRepository = getAdministeredItemRepository(item.domainType)
        AdministeredItem itemWithContents = specificAdministeredItemRepository.loadWithContent(item.id)
        return itemWithContents
    }

    void deleteAdministeredItem(AdministeredItem item) throws HttpException {
        if (item == null) {
            throw new InternalServerException("Null passed for deletion")
        }

        try {
            if (item instanceof Model) {
                accessControlService.checkRole(Role.CONTAINER_ADMIN, item)
            } else {
                deletePre(item)
                accessControlService.checkRole(Role.EDITOR, item)
            }

            AdministeredItemRepository specificAdministeredItemRepository = getAdministeredItemRepository(item.domainType)

            AdministeredItem itemWithContents = specificAdministeredItemRepository.loadWithContent(item.id)

            if (!contentsService.deleteWithContent(itemWithContents)) {
                throw new HttpStatusException(HttpStatus.NOT_FOUND, 'Not found for deletion: ' + item.label)
            }
        }
        catch (Throwable th) {
            if (th instanceof HttpException) {
                throw (HttpException) th
            }
            throw new InternalServerException("Deletion failed", th)
        }
    }

    // TODO: Wonder whether this works given the shadowing in the DTOs?
    private void connectFacets(AdministeredItem administeredItem) {
        if (administeredItem.metadata) {
            administeredItem.metadata.each {
                updateMultiAwareData(administeredItem, it)
            }
        }
        if (administeredItem.summaryMetadata) {
            administeredItem.summaryMetadata.each {
                updateMultiAwareData(administeredItem, it)
            }
        }
        if (administeredItem.rules) {
            administeredItem.rules.each {
                updateMultiAwareData(administeredItem, it)
            }
        }
        if (administeredItem.annotations) {
            administeredItem.annotations.each {
                updateMultiAwareData(administeredItem, it)
                if (it.childAnnotations) {
                    it.childAnnotations.forEach {child ->
                        updateMultiAwareData(administeredItem, child)
                    }
                }
            }
        }
        if (administeredItem.referenceFiles) {
            administeredItem.referenceFiles.each {
                updateMultiAwareData(administeredItem, it)
            }
        }
        if (administeredItem.edits) {
            administeredItem.edits.each {
                updateMultiAwareData(administeredItem, it)
            }
        }
        if (administeredItem instanceof Model) {
            if (((Model) administeredItem).versionLinks) {
                ((Model) administeredItem).versionLinks.each {
                    updateMultiAwareData(administeredItem, it)
                }
            }
        }
        if (administeredItem.semanticLinks) {
            administeredItem.semanticLinks.each {
                updateMultiAwareData(administeredItem, it)
            }
        }
    }

    private void updateMultiAwareData(AdministeredItem item, Facet it) {
        it.multiFacetAwareItemDomainType = item.domainType
        it.multiFacetAwareItemId = item.id
        it.multiFacetAwareItem = item
    }

    void saveVersionLinks(List<AdministeredItem> items) {
        List<VersionLink> versionLinks = []
        items.each {item ->
            if (item instanceof Model) {
                final Model modelItem = (Model) item
                if (modelItem.versionLinks) {
                    modelItem.versionLinks.each {
                        updateMultiAwareData(item, it)
                    }
                    versionLinks.addAll(modelItem.versionLinks)
                }
            }
        }
        versionLinks.each {
            if (it.id == null || !versionLinkCacheableRepository.existsById(it.id)) {
                versionLinkCacheableRepository.save(it)
            }
        }
    }

}
