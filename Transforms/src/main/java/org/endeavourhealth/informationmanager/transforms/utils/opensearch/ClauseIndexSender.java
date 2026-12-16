package org.endeavourhealth.informationmanager.transforms.utils.opensearch;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.client.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.endeavourhealth.imapi.model.search.ClauseDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.endeavourhealth.imapi.model.tripletree.TTIriRef.iri;


public class ClauseIndexSender {
	private static final int BATCH_SIZE = 5000;
	private static final Logger log = LoggerFactory.getLogger(OpenSearchSender.class);
	private final Client client = ClientBuilder.newClient();
	private final ObjectMapper om = new ObjectMapper();

	private final Map<String, Integer> preferredNameCount = new HashMap<>();
	// Env vars
	private final String osUrl = System.getenv("OPENSEARCH_URL");
	private final String osAuth = System.getenv("OPENSEARCH_AUTH");
	private final String index = System.getenv("OPENSEARCH_CLAUSE_INDEX");
	private WebTarget target;

	public void execute() throws Exception {
		om.setSerializationInclusion(JsonInclude.Include.NON_NULL);
		checkEnvs();
		checkIndexExists();
		int maxId = 0;
		target = client.target(osUrl).path("_bulk");
		Map<String, ClauseDocument> usedEntities = new UsedEntityCollector().getUsedEntities();
		log.info(" Found {} documents...", usedEntities.size());
		int mapNumber = 0;
		int batchSize=0;
		Map<String, ClauseDocument> batch = new HashMap<>();
		for (Map.Entry<String, ClauseDocument> entry : usedEntities.entrySet()) {
			batchSize++;
			String iri = entry.getKey();
			ClauseDocument doc= entry.getValue();
			batch.put(iri, doc);
			if (batchSize == 1000) {
				sendToIndex(batch);
				batchSize = 0;
				batch = new HashMap<>();
			}
		}
		if (batchSize > 0) {
			sendToIndex(batch);
		}
	}

	private void checkEnvs() {
		boolean missingEnvs = false;

		for (String env : Arrays.asList("OPENSEARCH_AUTH", "OPENSEARCH_URL", "OPENSEARCH_CLAUSE_INDEX", "GRAPH_SERVER", "GRAPH_REPO")) {
			String envData = System.getenv(env);
			if (envData == null || envData.isEmpty()) {
				log.error("Environment variable {} not set", env);
				missingEnvs = true;
			}
		}

		if (missingEnvs)
			System.exit(-1);
	}

	private void sendToIndex(Map<String, ClauseDocument> docs) throws JsonProcessingException, InterruptedException {
		StringJoiner batch = new StringJoiner("\n");
		for (ClauseDocument doc : docs.values()) {
			batch.add("{ \"create\" : { \"_index\": \"" + index + "\", \"_id\" : \"" + doc.getId() + "\" } }");
			batch.add(om.writeValueAsString(doc));
		}
		batch.add("\n");
		upload(batch.toString());
	}

	private void upload(String batch) throws InterruptedException {
		boolean retry;
		int retrySleep = 5;
		boolean done = false;
		int tries = 0;
		Entity<String> entity = Entity.entity(batch, MediaType.APPLICATION_JSON);
		Invocation.Builder req = target.request().header("Authorization", "Basic " + osAuth);
		while (!done && tries < 5) {
			try {
				tries++;
				do {
					log.info("Sending batch to Open search ...");
					retry = false;
					try (Response response = req.post(entity)) {

						if (response.getStatus() == 429) {
							retry = true;
							log.error("Queue full, retrying in {}s", retrySleep);
							TimeUnit.SECONDS.sleep(retrySleep);

							if (retrySleep < 60)
								retrySleep = retrySleep * 2;
						} else if (response.getStatus() == 403) {
							String responseData = response.readEntity(String.class);
							log.error(responseData);
							log.error("Potentially out of disk space");
							throw new IllegalStateException("Potential disk full");
						} else if (response.getStatus() != 200 /*&& response.getStatus() != 201*/) {
							String responseData = response.readEntity(String.class);
							log.error(responseData);
							throw new IllegalStateException("Error posting to OpenSearch");
						} else {
							retrySleep = 5;
							// Check for errors
							String responseData = response.readEntity(String.class);
							JsonNode responseJson = om.readTree(responseData);
							if (responseJson.has("errors") && responseJson.get("errors").asBoolean()) {
								log.error(responseData);
								throw new IllegalStateException("Error in batch");
							}
						}
					}
				} while (retry);
				log.info("Done.");
				done = true;
			} catch (Exception e) {
				log.error(e.getMessage());
				e.printStackTrace();
			}
		}
		if (tries == 5)
			throw new InterruptedException("Connectivity problem to open search");
	}

	private void checkIndexExists() throws IOException {

		try (Client client = ClientBuilder.newClient()) {
			WebTarget target = client.target(osUrl).path(index);
			boolean indexExists = false;
			try (Response response = target.request().header("Authorization", "Basic " + osAuth).head()) {
				if (response.getStatus() == 200) {
					System.out.println("Index " + index + " exists.");
					indexExists = true;
				} else {
					System.out.println("Index " + index + " does not exist. ");
				}
			}
			if (indexExists) {
				try (Response response = target
					.request()
					.header("Authorization", "Basic " + osAuth)
					.delete()) {
					if (response.getStatus() == 200) {
						System.out.println("Index deleted ");
					} else {
						throw new IOException("unable to delete sendToIndex . status = " + response.getStatus());
					}
				}
			}
			log.info("creating sendToIndex {} and default mappings", index);
			String mappings= """
				{
				  "settings": {
				    "analysis": {
				      "filter": {
				        "edge_2_20": { "type": "edge_ngram", "min_gram": 2, "max_gram": 20 },
				        "shingle_2_3": { "type": "shingle", "min_shingle_size": 2, "max_shingle_size": 3 }
				      },
				      "normalizer": { "lc": { "type": "custom", "filter": ["lowercase", "asciifolding"] } },
				      "analyzer": {
				        "prefix_index": { "tokenizer": "standard", "filter": ["lowercase", "asciifolding", "edge_2_20"] },
				        "shingle": { "tokenizer": "standard", "filter": ["lowercase", "asciifolding", "shingle_2_3"] }
				      }
				    }
				  },
				  "mappings": {
				    "properties": {
				      "kind": { "type": "keyword" },
				        "kindRank": { "type": "byte" },
				      "type": { "properties": { "iri": { "type": "keyword" }, "name": { "type": "keyword" } } },
				      "property": { "properties": { "iri": { "type": "keyword" }, "name": { "type": "keyword" } } },
				      "value": { "properties": { "iri": { "type": "keyword" }, "name": { "type": "keyword" } } },
				      "valueType": { "type": "keyword" },
				      "label": {
				        "type": "text", "analyzer": "standard",
				        "fields": {
				          "prefix": { "type": "text", "analyzer": "prefix_index", "search_analyzer": "standard" },
				          "shingle": { "type": "text", "analyzer": "shingle" },
				          "keyword": { "type": "keyword", "normalizer": "lc" }
				        }
				      },
				      "terms": { "type": "text", "analyzer": "standard",
				        "fields": {
				          "prefix": { "type": "text", "analyzer": "prefix_index", "search_analyzer": "standard" },
				          "keyword": { "type": "keyword", "normalizer": "lc" }
				        }
				      },
				      "keyTerms": { "type": "keyword" },
				      "memberOf": {
                "properties" : {
                "iri": {
                  "type": "keyword"
                		},
                "name" : {
                  "type" : "text"
                	}
                }
              },
				      "setUsageCount": { "type": "rank_feature" },
				      "weight": { "type": "rank_feature" },
				      "status": { "type": "keyword" },
				      "termLength": { "type": "short" }
				    }
				  }
				}
				""";
			try (Response response = target
				.request()
				.header("Authorization", "Basic " + osAuth)
				.put(Entity.entity(mappings, MediaType.APPLICATION_JSON))) {
				if (response.getStatus() == 200) {
					System.out.println("Index created and mappings applied ");
				} else {
					throw new IOException("unable to create sendToIndex = " + response.getStatus());
				}
			}
		}
	}


}
