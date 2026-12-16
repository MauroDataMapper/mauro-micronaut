package org.maurodata.folder

import io.micronaut.test.annotation.Sql
import jakarta.inject.Singleton
import org.maurodata.domain.folder.Folder
import org.maurodata.domain.model.version.CreateNewVersionData
import org.maurodata.domain.terminology.CodeSet
import org.maurodata.domain.terminology.Term
import org.maurodata.domain.terminology.Terminology
import org.maurodata.persistence.ContainerizedTest
import org.maurodata.testing.CommonDataSpec
import org.maurodata.web.ListResponse

@ContainerizedTest
@Singleton
@Sql(scripts = ["classpath:sql/tear-down.sql"], phase = Sql.Phase.AFTER_EACH)
class VersionedFolderCodeSetTermsIntegrationSpec extends CommonDataSpec {

    void "cloning a versioned folder keeps CodeSet term associations"() {
        given:
        Folder folder = folderApi.create(new Folder(label: 'Folder with CodeSet'))
        CodeSet codeSet = codeSetApi.create(folder.id, new CodeSet(label: 'CodeSet'))
        Terminology terminology = terminologyApi.create(folder.id, new Terminology(label: 'Terminology'))
        Term term = termApi.create(terminology.id, new Term(code: 'term-code', definition: 'Term definition'))
        codeSetApi.addTerm(codeSet.id, term.id)

        when:
        Folder clonedFolder = versionedFolderApi.createNewBranchModelVersion(
            folder.id, new CreateNewVersionData(branchName: 'main'))

        then:
        ListResponse<CodeSet> clonedCodeSets = codeSetApi.list(clonedFolder.id)
        clonedCodeSets.count == 1

        when:
        ListResponse<Term> clonedTerms = codeSetApi.listAllTermsInCodeSet(clonedCodeSets.items.first().id)

        then:
        clonedTerms.count == 1
        clonedTerms.items.first().code == term.code
    }
}
