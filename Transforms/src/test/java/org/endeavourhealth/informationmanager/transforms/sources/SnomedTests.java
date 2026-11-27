package org.endeavourhealth.informationmanager.transforms.sources;

import org.endeavourhealth.imapi.filer.rdf4j.TTTransactionFiler;
import org.endeavourhealth.imapi.model.tripletree.TTDocument;
import org.endeavourhealth.imapi.model.tripletree.TTEntity;
import org.endeavourhealth.imapi.vocabulary.GRAPH;
import org.endeavourhealth.imapi.vocabulary.IM;
import org.endeavourhealth.imapi.vocabulary.NAMESPACE;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.endeavourhealth.imapi.model.tripletree.TTIriRef.iri;

public class SnomedTests {
	public final String[] history = {
		".*\\\\HISTORY\\\\.*\\\\SnomedCT_UKClinicalRF2_.*\\\\Resources\\\\HistorySubstitutionTable\\\\xres2_HistorySubstitutionTable_Concepts_.*\\.txt",
	};
	private final Map<String, TTEntity> conceptMap = new HashMap<>();
	private final String SN = NAMESPACE.SNOMED.toString();

	//@Test
	public void importHistory() throws Exception {
		String path="C:\\Users\\david\\GithubRepos\\ImportData";
		TTDocument document = new TTDocument();
		int i = 0;
		for (String relationshipFile : history) {
			Path file = ImportUtils.findFilesForId(path, relationshipFile).get(0);
			try (BufferedReader reader = new BufferedReader(new FileReader(file.toFile()))) {
				reader.readLine(); // NOSONAR - Skip header
				String line = reader.readLine();
				while (line != null && !line.isEmpty()) {
					String[] fields = line.split("\t");
					String supertype = fields[2];
					String subtype= fields[0];
					String newStatus= fields[3];
					int ambiguity= Integer.parseInt(fields[5]);
					if (newStatus.equals("0")&&ambiguity <3&&!subtype.equals(supertype)){
						TTEntity subEntity = conceptMap.get(subtype);
						if (subEntity == null) {
							subEntity = new TTEntity().setIri(SN + subtype)
								.setCrud(iri(IM.ADD_QUADS));
							document.addEntity(subEntity);
							conceptMap.put(subtype, subEntity);
						}
						subEntity.addObject(iri(IM.SUBSUMED_BY),iri(SN + supertype));
					}
					line = reader.readLine();
				}
			}
		}
		try (TTTransactionFiler filer= new TTTransactionFiler(GRAPH.IM)){
			TTTransactionFiler.disableIm1Deltas();
			 filer.fileDocument(document);

		}
	}

}
