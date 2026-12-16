package org.maurodata.terminology

import org.maurodata.domain.diff.ObjectDiff
import org.maurodata.domain.model.version.CreateNewVersionData
import org.maurodata.domain.model.version.FinaliseData
import org.maurodata.domain.model.version.VersionChangeType
import io.micronaut.test.annotation.Sql
import jakarta.inject.Singleton
import spock.lang.Shared
import org.maurodata.domain.diff.DiffBuilder
import org.maurodata.domain.folder.Folder
import org.maurodata.domain.terminology.CodeSet
import org.maurodata.domain.terminology.Term
import org.maurodata.domain.terminology.Terminology
import org.maurodata.persistence.ContainerizedTest
import org.maurodata.testing.CommonDataSpec
import org.maurodata.web.ListResponse

@ContainerizedTest
@Singleton
@Sql(scripts = ["classpath:sql/tear-down.sql"], phase = Sql.Phase.AFTER_EACH)
class CodeSetNewBranchVersionIntegrationSpec extends CommonDataSpec {

    @Shared
    UUID folderId
    @Shared
    UUID terminologyId
    @Shared
    UUID termId
    @Shared
    UUID referenceFileId
    @Shared
    UUID codeSetId


    void setup() {
        folderId = folderApi.create(folder()).id
        codeSetId = codeSetApi.create(folderId, codeSet()).id

        terminologyId = terminologyApi.create(folderId, terminologyPayload()).id

        termId = termApi.create(terminologyId, termPayload()).id
        //add term to codeSet
        codeSetApi.addTerm(codeSetId, termId)

        referenceFileId = referenceFileApi.create("codeSet", codeSetId, referenceFilePayload()).id
    }

    void "test newBranchModelVersion -should clone new codeSet and facets (administered items), keeping original associations (terms)"() {
        when:
        CodeSet newBranchVersion = codeSetApi.createNewBranchModelVersion(
            codeSetId, new CreateNewVersionData(branchName: 'new branch name'))

        then:
        newBranchVersion
        //check facets carried over
        newBranchVersion.referenceFiles.size() == 1
        newBranchVersion.referenceFiles[0].id != referenceFileId

        when:
        ObjectDiff objectDiff = codeSetApi.diffModels(codeSetId, newBranchVersion.id)

        then:
        objectDiff
        //branchName and path will differ
        objectDiff.diffs.each { [DiffBuilder.BRANCH_NAME,  DiffBuilder.PATH_MODEL_IDENTIFIER].contains(it.name) }
        objectDiff.numberOfDiffs == 2

    }

    void "new VersionedFolder version keeps CodeSet terms from finalized terminologies outside its folder"() {
        given:
        Folder externalFolder = folderApi.create(folder('External terms'))
        Terminology finalizedTerminology = terminologyApi.create(
            externalFolder.id, terminologyPayload('Finalized terminology'))
        Term finalizedTerm = termApi.create(
            finalizedTerminology.id, new Term(code: 'FINALIZED-TERM', definition: 'Term in finalized terminology'))
        terminologyApi.finalise(
            finalizedTerminology.id, new FinaliseData(versionChangeType: VersionChangeType.MAJOR))

        Folder nestedTermsParent = folderApi.create(folder('Published terminology folder parent'))
        Folder publishedFolder = Folder.build {
            finalised true
            modelVersion '1.0.0'
            label 'Published terminology folder'
            terminology {
                label 'Nested terminology'
                term {
                    code 'NESTED-TERM'
                    definition 'Term in nested terminology'
                }
            }
        }
        UUID publishedFolderId = importFolder(publishedFolder, nestedTermsParent)
        Terminology nestedTerminology = terminologyApi.list(publishedFolderId).items.first()
        Term nestedTerm = termApi.list(nestedTerminology.id).items.first()

        Folder codeSetFolder = folderApi.create(folder('External terms CodeSet folder'))
        Terminology localTerminology = terminologyApi.create(
            codeSetFolder.id, terminologyPayload('Local terminology'))
        termApi.create(localTerminology.id, new Term(code: 'LOCAL-TERM', definition: 'Term in the CodeSet folder'))
        CodeSet externalTermsCodeSet = codeSetApi.create(codeSetFolder.id, codeSet('External terms CodeSet'))
        codeSetApi.addTerm(externalTermsCodeSet.id, finalizedTerm.id)
        codeSetApi.addTerm(externalTermsCodeSet.id, nestedTerm.id)

        when:
        Folder branchedFolder = versionedFolderApi.createNewBranchModelVersion(
            codeSetFolder.id, new CreateNewVersionData(branchName: 'external terms branch'))

        then:
        ListResponse<CodeSet> branchedCodeSets = codeSetApi.list(branchedFolder.id)
        branchedCodeSets.count == 1

        when:
        ListResponse<Term> branchedTerms = codeSetApi.listAllTermsInCodeSet(branchedCodeSets.items.first().id)

        then:
        branchedTerms.items*.id.sort() == [finalizedTerm.id, nestedTerm.id].sort()
    }


}
