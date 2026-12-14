# Clause Index Generator– Specification

Status: Draft · Source requirements: [`ClauseIndex.md`](ClauseIndex.md)

## 1. Purpose

To create an open search resource for autocomplete and fuzzy search of clause candidates.

## 2. Scope

In scope
- A dedicated OpenSearch index (the *clause index*) and the job that builds it from the IM graph (GraphDB).
- An autocomplete search, and a fuzzy fallback search, over that index.
- A REST endpoint that returns ranked candidates, each with a generated IMQ clause.

Out of scope
- UI behaviour beyond the contract in §7 (the client debounces input and renders groups).
- Changes to the existing entity index (`OPENSEARCH_INDEX`) or its queries in `IMQToOS`.

## 3. Business requirements

| ID | Requirement |
|----|-------------|
| BR-1 | Given Given free text of ≥ 2 characters, return candidate clause parameters ranked by relevance, then by weighting. |
| BR-2 | A candidate is either a property, a concept set, or a concept.| 
|BR-3 |  Should return a list of candidates with properties for the user to select and a property path to the query base type|



## 4. Source resources (from the IM graph)

| # | Resource | IM source |
|---|----------|-----------|
| R1 | Concepts (iri, label, synonyms) | `rdfs:label`, `im:hasTermCode/rdfs:label`, `im:status` |
| R2 | Concept sets (iri, label) | entities of type `im:ConceptSet|
| R3 | set -> concept membership | `?set im:hasMember ?concept |
| R4 | Health record types (iri, label) | `sh:NodeShape` data models (`DataModelEntity`), excluding `im:abstract true` |
| R5 | Properties per type, with value type | `?type sh:property ?p . ?p sh:path ?path` with one of `sh:class` (concept range / set), `sh:datatype` (literal), `sh:node` (linked type). Reuse the SPARQL patterns in `DataModelRepository.getPropertySql` and `getPropertyValueSet`. |
| R6 | Set → (type, property) binding | `?set im:binding [ sh:path ?path ; sh:node ?type ]`. This is the same `"path node"` pair already written to `EntityDocument.binding`. |
| R7 | Weighting | `im:usedSetCount` on concepts. Derived values for sets/properties are in §5.4. |

## 5. Technical design

### 5.1 Index

- Name taken from env var `OPENSEARCH_CLAUSE_INDEX` (default `clause`). Physical indexes are versioned (`clause_v{yyyyMMddHHmm}`) behind that alias, so a rebuild can swap atomically.
- Uses the same connection settings as today: `OPENSEARCH_URL`, `OPENSEARCH_AUTH`.

#####  Document model – `ClauseDocument` (Kotlin, `model/search`)

One document per selectable candidate.

| Field | OS type | Notes |
|-------|---------|-------|
| `id` | keyword | Deterministic: `sha1(kind|type|property|value)`. Rebuilds overwrite the same ids instead of duplicating. |
| `kind` | keyword | `PROPERTY`, `SET`, `CONCEPT` |
| `kindRank` | byte | Derived from `kind` (`ClauseKind.ordinal`): PROPERTY=0, SET=1, CONCEPT=2. First sort key, so results come back as Properties, then Sets, then Concepts. |
| `type` | object `{iri: keyword, name: keyword}` | Health record type |
| `paths` | text | the paths from a concept set or property to the types.|
| `usedSetCount` | integer | the number of sets that use this concept|
| `value` | object `{iri, name}` | Set or concept. Absent for `PROPERTY`. |
| `valueType` | keyword | Value type IRI: `sh:datatype`, `sh:class` or `sh:node` |
| `label` | text + subfields | The primary display text (see below) |
| `terms` | text + subfields | All synonyms of the matched entity (term codes, preferred name) |
| `keyTerm` | keyword | Normalised prefix keys, built the same way as `EntityDocument.addTermCode`: strip `[ '()\-_./,]`, lowercase, max 30 chars, one per term |
| `memberOf` | keyword[] | (CONCEPT only) Set IRIs, so a concept hit can be expanded to its sets (FR-4) |
| `weight` | rank_feature | Normalised ranking weight (§5.4) |
| `status` | keyword | Used to exclude inactive entries (FR-9) |
| `termLength` | short | Length of the shortest term. Tie-breaker: shorter labels rank higher, matching current `termCode.length` scoring. |

`label` / `terms` sub-fields:
- `.prefix` – edge n-gram analyser (`min_gram 2`, `max_gram 20`, lowercase + asciifolding) at index time, `standard` at search time.
- `.shingle` – standard + shingle (2–3) to reward adjacent word matches ("blood pressure").
- `.keyword` – exact lowercase normaliser, used for exact-match boosting.

##### Mapping (abridged)

```json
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
      "keyTerm": { "type": "keyword" },
      "memberOf": { "type": "keyword" },
      "weight": { "type": "rank_feature" },
      "status": { "type": "keyword" },
      "termLength": { "type": "short" }
    }
  }
}
```

The full mapping is kept as a resource: `src/main/resources/opensearch/clause-index.json`.

### 5.2 Index build

#### UsedEntityCollector

Collects the entities used in queries consisting of properties, types, concepts and concept sets and constructs the membership relationship, used set count and the paths to the base type

Returns a map of iris to TTEntity definitions to act as the source for use in the Clause index Sender

#### ClauseIndexSender

Sends the index to OpenSearch by
1. Checks for presence of index and deletes it if it exists
2. From the map of TTEntities created a batches of clause documents with properties mapped from TTEntity definitions
3. Sends the batches to OpenSearch

