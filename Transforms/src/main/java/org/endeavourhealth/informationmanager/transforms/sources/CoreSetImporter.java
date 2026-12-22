package org.endeavourhealth.informationmanager.transforms.sources;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.endeavourhealth.imapi.filer.*;
import org.endeavourhealth.imapi.logic.reasoner.Reasoner;
import org.endeavourhealth.imapi.model.tripletree.*;
import org.endeavourhealth.imapi.vocabulary.IM;
import org.endeavourhealth.informationmanager.transforms.models.ImportException;
import org.endeavourhealth.informationmanager.transforms.models.TTImport;
import org.endeavourhealth.informationmanager.transforms.models.TTImportConfig;
import org.endeavourhealth.imapi.model.imq.QueryException;
import org.endeavourhealth.imapi.transforms.TTManager;
import org.endeavourhealth.imapi.vocabulary.GRAPH;
import org.endeavourhealth.imapi.vocabulary.NAMESPACE;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.endeavourhealth.imapi.model.tripletree.TTIriRef.iri;

public class CoreSetImporter implements TTImport {
	private static final Logger LOG = LoggerFactory.getLogger(CoreImporter.class);
	private static final String[] lookups = {".*\\\\Ethnicity\\\\Ethnicity_Lookup_v3.txt"};
	private static final String semanticMapFolder= NAMESPACE.IM + "SemanticMaps";
	private static final String predictorSemanticMapFolder= NAMESPACE.IM + "EP_SemanticMaps";
	private final String supersetFolder = NAMESPACE.IM + "QSupersets";


	private static final String[] coreEntities = {
		".*\\\\DiscoveryCore\\\\Sets.json",
		".*\\\\DiscoveryCore\\\\Sets-KnowDiabetes.json",
		".*\\\\FHIR\\\\FHIROntology.json"
	};
	private final TTIriRef projectsFolder = TTIriRef.iri(NAMESPACE.IM + "EP_0");

	private static final String INFERRED_SUFFIX = "-inferred.json";

	private static void generateInferred(TTImportConfig config) throws IOException, OWLOntologyCreationException {

		for (String coreFile : coreEntities) {
			if (!coreFile.contains(INFERRED_SUFFIX)) {
				try (TTManager manager = new TTManager()) {
					Path path = ImportUtils.findFileForId(config.getFolder(), coreFile);
					TTDocument document = manager.loadDocument(path.toFile());
					if (".*\\\\DiscoveryCore\\\\CoreOntology.json".equals(coreFile)) {
						codeToString(document);
					}
					LOG.info("Generating inferred document from {}", coreFile);
					Reasoner reasoner = new Reasoner();
					TTDocument inferred = reasoner.generateInferred(document);
					inferred = reasoner.inheritShapeProperties(inferred);
					try (TTManager inferredManager = new TTManager()) {
						inferredManager.setDocument(inferred);
						String inferredFile = path.toString().substring(0, path.toString().indexOf(".json")) + INFERRED_SUFFIX;
						inferredManager.saveDocument(new File(inferredFile));
					}
				}

			}

		}
	}

	public static void codeToString(TTDocument document) {
		document.getEntities().forEach(e -> {
			if (e.getCode() != null) {
				String code = e.getCode().toString();
				e.setCode(code);
			}
		});
	}

	public void validateFiles(String inFolder) {
		ImportUtils.validateFiles(inFolder, coreEntities, lookups);
	}

	/**
	 * Imports the core ontology document
	 *
	 * @param config import config
	 * @return TTImport object builder pattern
	 * @throws Exception invalid document
	 */
	@Override
	public void importData(TTImportConfig config) throws ImportException {
		importPredictorSets(config.getFolder());
		try {
			LOG.info("Generating inferred ontologies...");
			generateInferred(config);
			LOG.info("Importing Core entities");
			for (String coreFile : coreEntities) {
				if (!coreFile.contains(INFERRED_SUFFIX))
					coreFile = coreFile.substring(0, coreFile.indexOf(".json")) + INFERRED_SUFFIX;
				try (TTManager manager = new TTManager()) {
					Path path = ImportUtils.findFileForId(config.getFolder(), coreFile);
					manager.loadDocument(path.toFile());
					TTDocument document = manager.getDocument();
					LOG.info("Filing {}", coreFile);
					try (TTDocumentFiler filer = TTFilerFactory.getDocumentFiler(GRAPH.IM)) {
						try {
							filer.fileDocument(document);
						} catch (TTFilerException | QueryException e) {
							throw new IOException(e.getMessage());
						}
					}
				}
			}
		} catch (Exception e) {
			throw new ImportException(e.getMessage(), e);
		}
		try (CoreEthnicityImport ethnicityImport = new CoreEthnicityImport()) {
			ethnicityImport.importData(config);
		} catch (Exception ex) {
			throw new ImportException(ex.getMessage(), ex);
		}

	}

	private void importPredictorSets(String sourceFolder) throws ImportException {
		try {
			try (TTManager manager = new TTManager()) {
				TTDocument document = manager.createDocument();
				addTopFolders(document);
				Map<String, TTEntity> entities = new HashMap<>();
				try (BufferedReader reader = new BufferedReader(new FileReader(sourceFolder+"\\DiscoveryCore\\"+"PredictorSets.txt"))) {
					String line = reader.readLine();
					int counter = 0;
					while ((line = reader.readLine()) != null) {
						line=line.replace("\"","");
						String[] fields = line.split("\t");
						String set = fields[0];
						String setLabel = fields[1];
						String superset = fields[2];
						String folder = fields[3];
						String folderLabel = fields[4];
						String entailed = fields.length > 5 ? fields[5] : "";
						String members = fields.length > 6 ? fields[6] : "";
						TTEntity setEntity= entities.get(set);
						if(setEntity==null){
							setEntity= new TTEntity()
								.setIri(set)
								.setName(setLabel)
								.setScheme(iri(NAMESPACE.IM))
								.addType(iri(IM.CONCEPT_SET));
							document.addEntity(setEntity);
							entities.put(set,setEntity);
						}
						if (!superset.isEmpty()){
							setEntity.addObject(iri(IM.IS_SUBSET_OF),iri(superset));
						}
						if (!folder.isEmpty()){
							setEntity.addObject(iri(IM.IS_CONTAINED_IN),iri(folder));
						}
						if (!entailed.isEmpty()){
							setEntity.set(iri(IM.ENTAILED_MEMBER),convertEntailed(entailed));
						}
						if (!members.isEmpty()){
							setEntity.set(iri(IM.HAS_MEMBER),convertMembers(members));
						}
						if (!folder.isEmpty()){
							TTEntity folderEntity= entities.get(folder);
							if (folderEntity== null){
								folderEntity= new TTEntity()
									.setIri(folder)
									.setName(folderLabel)
									.addType(iri(IM.FOLDER));
								folderEntity.addObject(iri(IM.IS_CONTAINED_IN),projectsFolder);
								entities.put(folder,folderEntity);
							}
						}
					}
				}

		LOG.info("Filing {}", "predictor sets");
		try (TTDocumentFiler filer = TTFilerFactory.getDocumentFiler(GRAPH.IM)) {
			try {
				filer.fileDocument(document);
			} catch (TTFilerException | QueryException e) {
				throw new IOException(e.getMessage());
			}
		}
			} catch (Exception ex) {
				throw new ImportException(ex.getMessage(), ex);
			}
		} catch (Exception ex) {
			throw new ImportException(ex.getMessage(), ex);
		}
	}
	private TTArray convertMembers(String members){
		TTArray array = new TTArray();
		String[] memberSet= members.split("~");
		for (String member : memberSet){
			array.add(iri(member));
		}
		return array;
	}

	private TTArray convertEntailed(String entailed){
		TTArray array = new TTArray();
		String[] entailedMembers= entailed.split("~");
		for (String entailedMember : entailedMembers){
			String entails= entailedMember.split("\\|")[0];
			String iri= entailedMember.split("\\|")[1];
			array.add(new TTNode().set(IM.IS,iri(iri)).set(IM.ENTAILMENT,TTLiteral.literal(entails)));
		}
		return array;
	}
	private void addTopFolders(TTDocument document) {
		TTEntity folder = new TTEntity()
			.setIri(NAMESPACE.IM + "EP_0")
			.addType(iri(IM.FOLDER))
			.setScheme(NAMESPACE.IM.asIri())
			.setName("Predictor sets")
			.setDescription("Folder containing sets that might be used in prediction algorithms");
		folder.addObject(iri(IM.CONTENT_TYPE), iri(IM.CONCEPT_SET));
		document.addEntity(folder);
		folder.set(iri(IM.IS_CONTAINED_IN), TTIriRef.iri(NAMESPACE.IM + "QueryConceptSets"));
		TTEntity qFolder = new TTEntity()
			.setIri(predictorSemanticMapFolder)
			.addType(iri(IM.FOLDER))
			.setScheme(NAMESPACE.IM.asIri())
			.setName("Predictor Semantic Maps")
			.setDescription("Folder containing semantic map defincitions for prediction algorithms");
		qFolder.addObject(iri(IM.CONTENT_TYPE), iri(IM.SEMANTIC_MAP));
		document.addEntity(qFolder);
		qFolder.set(iri(IM.IS_CONTAINED_IN), TTIriRef.iri(semanticMapFolder));
		qFolder = new TTEntity()
			.setIri(supersetFolder)
			.addType(iri(IM.FOLDER))
			.setScheme(NAMESPACE.IM.asIri())
			.setName("Q Supersets")
			.setDescription("Folder containing supersets of Qcode groups");
		qFolder.addObject(iri(IM.CONTENT_TYPE), iri(IM.CONCEPT_SET));
		document.addEntity(qFolder);
		qFolder.set(iri(IM.IS_CONTAINED_IN), projectsFolder);
	}




	@Override
public void close() throws Exception {
	}
}
