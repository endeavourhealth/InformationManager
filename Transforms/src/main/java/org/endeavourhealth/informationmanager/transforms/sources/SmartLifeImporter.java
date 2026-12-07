package org.endeavourhealth.informationmanager.transforms.sources;

import org.endeavourhealth.imapi.filer.TTDocumentFiler;
import org.endeavourhealth.imapi.filer.TTFilerException;
import org.endeavourhealth.imapi.filer.TTFilerFactory;
import org.endeavourhealth.imapi.transforms.EqdToIMQ;
import org.endeavourhealth.imapi.utility.ThreadContext;
import org.endeavourhealth.imapi.vocabulary.GRAPH;
import org.endeavourhealth.imapi.vocabulary.NAMESPACE;
import org.endeavourhealth.informationmanager.transforms.ZipUtils;
import org.endeavourhealth.informationmanager.transforms.models.TTImportConfig;
import org.endeavourhealth.imapi.model.tripletree.*;
import org.endeavourhealth.imapi.transforms.TTManager;
import org.endeavourhealth.imapi.vocabulary.IM;
import org.endeavourhealth.informationmanager.transforms.models.ImportException;
import org.endeavourhealth.informationmanager.transforms.models.TTImport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.endeavourhealth.imapi.model.tripletree.TTIriRef.iri;


public class SmartLifeImporter implements TTImport {
	private static final String[] queries = {".*\\\\Smartlife"};
	private static final String[] libraries = {".*\\\\Smartlife\\\\Library\\\\Library.zip"};
	private static final String[] dataMapFile = {".*\\\\EQD\\\\EqdDataMap.properties"};
	private static final String[] uuidLabels = {".*\\\\EQD\\\\uuidLabels.properties"};
	private static final String[] autoNamedSets = {".*\\\\EQD\\\\AutoNamedSets.txt"};
	private static final String[] autoNamedClauses = {".*\\\\EQD\\\\AutoNamedClauses.txt"};
	private static final String[] libraryRefsets = {".*\\\\Smartlife\\\\LibraryRefsets.txt"};
	private static final String[] indicators = {
		".*\\\\Smartlife\\\\Indicator-query.txt"
	};
	private final GRAPH fileGraph = GRAPH.IM;
	private String mainFolder;
	private String setFolder;
	private static final Logger LOG = LoggerFactory.getLogger(SnomedImporter.class);

	@Override
	public void importData(TTImportConfig config) throws ImportException {
    ThreadContext.setUserGraphs(List.of(GRAPH.IM, GRAPH.SMARTLIFE));
		try {
			importLibraryRefsets(config.getFolder());
		} catch (Exception e){
			throw new ImportException("Unable to import library refsets",e);
		}
		try {
			Path zip = ImportUtils.findFileForId(config.getFolder(), libraries[0]);
			ZipUtils.unzipFile(zip.getFileName().toString(), zip.getParent().toString());
		} catch (IOException e) {
			throw new ImportException("Unable to unzip smartlife library",e);
		}

		try (TTManager manager = new TTManager()){
			TTDocument document = manager.createDocument();
			createFolders(document);
			List<String> defaultTypes= List.of(IM.QUERY.toString(),IM.CONCEPT_SET.toString(),IM.INDICATOR.toString());
			TTEntity namespaceEntity = manager.createNamespaceEntity(NAMESPACE.SMARTLIFE, "Smartlife health graph", "Smartlife library of value sets, queries and profiles");
			document.addEntity(namespaceEntity);
			TTEntity defaultScheme = new TTEntity()
				.setCrud(iri(IM.ADD_QUADS))
					.setIri(IM.QUERY.toString())
						.addObject(iri(IM.DEFAULT_SCHEME),iri(NAMESPACE.SMARTLIFE.toString()));
			document.addEntity(defaultScheme);
			defaultScheme = new TTEntity()
				.setCrud(iri(IM.ADD_QUADS))
				.setIri(IM.CONCEPT_SET.toString())
				.addObject(iri(IM.DEFAULT_SCHEME),iri(NAMESPACE.SMARTLIFE.toString()));
			document.addEntity(defaultScheme);
			try (TTDocumentFiler filer = TTFilerFactory.getDocumentFiler(fileGraph)) {
				filer.fileDocument(document);
			}
			catch (Exception ex) {
				throw new ImportException(ex.getMessage(), ex);
			}
			document = manager.createDocument();
			try {
				EQDImporter eqdImporter = new EQDImporter(false);
				eqdImporter.loadAndConvert(config,manager,queries[0],NAMESPACE.SMARTLIFE,dataMapFile[0],
					uuidLabels[0],mainFolder,setFolder,autoNamedSets[0],autoNamedClauses[0]);
			}
			catch (Exception ex) {
				throw new ImportException(ex.getMessage(), ex);
			}
			try (TTDocumentFiler filer = TTFilerFactory.getDocumentFiler(fileGraph)) {
				filer.fileDocument(document);
			}
			catch (Exception ex) {
				throw new ImportException(ex.getMessage(), ex);
			}
		try {
			new IndicatorImporter().generate(config.getFolder()+"\\Smartlife\\Indicator-query.txt",
				"http://smartlifehealth.info/smh#SmartLifeIndicators", "Smartlife indicators",NAMESPACE.SMARTLIFE);
				} catch (Exception e) {
			throw new ImportException("Unable to generate indicators",e);
			}
		}
	}

	
	private void importLibraryRefsets(String path) throws IOException {
		int i = 0;
		Map<String,TTEntity> refsetMap = new HashMap<>();
		for (String library : libraryRefsets) {
			List<Path> paths = ImportUtils.findFilesForId(path, library);
			for (Path file : paths) {
				LOG.info("Processing usages in {}", file.getFileName().toString());
				try (BufferedReader reader = new BufferedReader(new FileReader(file.toFile()))) {
					String line = reader.readLine();
					while (line != null && !line.isEmpty()) {
						processLibraryRefsetLine(line,refsetMap);
						i++;
						line = reader.readLine();
					}

				}
			}
		}
		LOG.info("Imported {} libraryRefsets", i);
		EqdToIMQ.setLibraryRefsets(refsetMap);
	}

	private void processLibraryRefsetLine(String line,Map<String,TTEntity> refsetMap) {
		String[] fields = line.split("\t");
		refsetMap.put(fields[1],
			new TTEntity()
				.setIri(NAMESPACE.SNOMED+fields[5])
				.setName(fields[4])
				.addType(iri(NAMESPACE.IM+fields[6])));
	}


	private void createFolders(TTDocument document) {
		TTEntity folder = new TTEntity()
			.setIri(NAMESPACE.SMARTLIFE + "Q_SmartLifeQueries")
			.setName("SmartLife queries")
			.addType(iri(IM.FOLDER))
			.setScheme(iri(NAMESPACE.SMARTLIFE))
			.set(iri(IM.IS_CONTAINED_IN), iri(NAMESPACE.IM + "Q_Queries"));
		folder.addObject(iri(IM.CONTENT_TYPE), iri(IM.QUERY));
		document.addEntity(folder);
		mainFolder= folder.getIri();
		folder = new TTEntity()
			.setIri(NAMESPACE.SMARTLIFE + "CSET_SmartLifeConceptSets")
			.setName("Smart Life Health value set library")
			.addType(iri(IM.FOLDER))
			.setScheme(iri(NAMESPACE.SMARTLIFE))
			.set(iri(IM.IS_CONTAINED_IN), TTIriRef.iri(NAMESPACE.IM + "QueryConceptSets"));
		folder.addObject(iri(IM.CONTENT_TYPE), iri(IM.CONCEPT_SET));
		document.addEntity(folder);
		setFolder= folder.getIri();
		folder = new TTEntity()
			.setIri(NAMESPACE.SMARTLIFE + "SmartLifeIndicators")
			.setName("Smart Life indicators")
			.addType(iri(IM.FOLDER))
			.setScheme(iri(NAMESPACE.SMARTLIFE))
			.set(iri(IM.IS_CONTAINED_IN), TTIriRef.iri(NAMESPACE.IM + "Indicators"))
				.addObject(iri(IM.CONTENT_TYPE), iri(IM.INDICATOR));
		document.addEntity(folder);
	}

	@Override
	public void validateFiles(String inFolder) throws TTFilerException {
		ImportUtils.validateFiles(inFolder, queries,indicators,uuidLabels,libraryRefsets);
	}


	@Override
	public void close() throws Exception {

	}
}
