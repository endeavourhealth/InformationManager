package org.endeavourhealth.informationmanager.utils.opensearch;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.rdf4j.query.BindingSet;
import org.eclipse.rdf4j.query.TupleQuery;
import org.eclipse.rdf4j.query.TupleQueryResult;
import org.endeavourhealth.imapi.dataaccess.databases.IMDB;
import org.endeavourhealth.imapi.model.imq.*;
import org.endeavourhealth.imapi.model.tripletree.TTArray;
import org.endeavourhealth.imapi.model.tripletree.TTEntity;
import org.endeavourhealth.imapi.model.tripletree.TTLiteral;
import org.endeavourhealth.imapi.vocabulary.IM;
import org.endeavourhealth.imapi.vocabulary.NAMESPACE;
import org.endeavourhealth.imapi.vocabulary.RDF;
import org.endeavourhealth.imapi.vocabulary.SHACL;

import java.util.*;
import java.util.stream.Collectors;

import static org.endeavourhealth.imapi.model.tripletree.TTIriRef.iri;

public class UsedEntityCollector {
	public final Map<String, Query> queries = new HashMap<>();
	public  final Map<String,Integer> querySets = new HashMap<>();
	public  final Map<String, TTEntity> usedEntities= new HashMap<>();
	public final Map<String,String> typeMap = new HashMap<>();



	public Map<String, TTEntity> getUsedEntities() throws Exception {
		getQueries();
		getElements();
		getUsedSetConcepts();
		getConceptTerms();
		return usedEntities;
	}

	private void getConceptTerms() {
		int batchMember=0;
		Set<String> iris= new HashSet<>();
		for (Map.Entry<String,TTEntity> entry : usedEntities.entrySet()) {
			batchMember++;
			iris.add(entry.getKey());
			if (batchMember==500) {
				getTerms(iris);
				iris.clear();
				batchMember=0;
			}
		}
		if (!iris.isEmpty())
			getTerms(iris);
	}

	private void getTerms(Set<String> iris) {
		String sql= """
			Select ?c ?term ?termType
			where {
			Values ?c {%s}
			    ?c rdf:type ?types.
			    {
			    ?c rdfs:label ?term.
			        bind ("name" as ?termType)
			    }
			    union {
			    	?c im:hasTermCode ?termCode.
			    	?termCode rdfs:label ?term.
			        Bind ("synonym" as ?termType)
			    	}
			    union {
			        ?c im:code ?term.
			        Bind ("code" as ?termType)
			        }
			    union {
			        ?c im:alternativeCode ?term.
			        Bind ("code" as ?termType)
			    }
			}
			""".formatted(iris.stream().map(s -> "<" + s + ">").collect(Collectors.joining(" ")));
		try (IMDB conn = IMDB.getConnection()) {
			TupleQuery qry = conn.prepareTupleSparql(sql);
			try (TupleQueryResult rs = qry.evaluate()) {
				while (rs.hasNext()) {
					BindingSet bs = rs.next();
					TTEntity entity= usedEntities.get(bs.getValue("c").stringValue());
					entity.addObject(iri(IM.KEY_TERM),TTLiteral.literal(bs.getValue("term").stringValue()));
					if (bs.getValue("termType").stringValue().equals("code")) {
						entity.set(IM.CODE, TTLiteral.literal(bs.getValue("term").stringValue()));
					}
					if (bs.getValue("termType").stringValue().equals("name")) {
						entity.setName(bs.getValue("term").stringValue());
					}
				}
			}
		}

	}


	private void getUsedSetConcepts() {
		String sql= """
			
			SELECT ?set ?member ?memberLabel ?status ?usage ?setCount
			WHERE {
			    ?query im:uses ?set.
			    ?set rdf:type im:ConceptSet.
			    ?set im:hasMember ?member.
			    ?member rdfs:label ?memberLabel.
			    ?member im:status ?status.
			    OPTIONAL {
			        ?member im:usageTotal ?usage.
			    }
			    FILTER(?usage > 1)
			    {
			        SELECT ?member (SUM(?queryCount) AS ?setCount)
			        WHERE {
			            {
			                SELECT ?memberSet (COUNT(DISTINCT ?query) AS ?queryCount)
			                WHERE {
			                    ?query im:uses ?memberSet.
			                    ?memberSet rdf:type im:ConceptSet.
			                }
			                GROUP BY ?memberSet
			            }
			            ?memberSet im:hasMember ?member.
			        }
			        GROUP BY ?member
			    }
			}
			""";
		try (IMDB conn = IMDB.getConnection()) {
			TupleQuery qry = conn.prepareTupleSparql(sql);
			try (TupleQueryResult rs = qry.evaluate()) {
				while (rs.hasNext()) {
					BindingSet bs = rs.next();
					TTEntity entity= usedEntities.get(bs.getValue("member").stringValue());
					if (entity==null) {
						entity= new TTEntity();
						entity.setIri(bs.getValue("member").stringValue());
						entity.addType(iri(IM.CONCEPT));
						usedEntities.put(entity.getIri(), entity);
					}
					entity.set(IM.HAS_STATUS,(iri(bs.getValue("status").stringValue())));
					if (bs.getValue("setCount")!=null) {
						Integer setCount = Integer.parseInt(bs.getValue("setCount").stringValue());
						entity.set(NAMESPACE.IM+"usedSetCount", TTLiteral.literal(setCount));
					}
					if (bs.getValue("usage")!=null) {
						Integer nationalUsage = Integer.parseInt(bs.getValue("usage").stringValue());
						entity.set(IM.USAGE_TOTAL, TTLiteral.literal(nationalUsage));
					}
					entity.addObject(iri(IM.IS_MEMBER_OF), iri(bs.getValue("set").stringValue()));
				}
			}
		}
	}





	private void getElements() {
		for (Map.Entry<String, Query> entry:queries.entrySet()){
			Query query = entry.getValue();
			typeMap.clear();
			getConceptsFromQuery(query);
			getConceptsFromColumnGroups(query);
		}
	}

	private void getConceptsFromColumnGroups(Query match) {
		if (match.getColumnGroup()==null)
			return;
		for (Query queryColumnGroup:match.getColumnGroup()){
			getConceptsFromQuery(queryColumnGroup);
		}
	}

	private void getConceptsFromQuery(Query match) {
		if (match.getAs()!=null)
			typeMap.put(match.getAs(),match.getTypeOf().getIri());
		if (match.getTypeOf()!=null){
			if (match.getTypeOf().getIri()!=null) {
				TTEntity usedType= usedEntities.get(match.getTypeOf().getIri());
				if (usedType==null){
					usedType= new TTEntity().setIri(match.getTypeOf().getIri())
							.addType(iri(SHACL.NODESHAPE));
					usedEntities.put(match.getTypeOf().getIri(),usedType);

				}
				if (usedType.get(IM.USAGE_STATS)!=null){
					usedType.set(IM.USAGE_STATS, TTLiteral.literal(usedType.get(IM.USAGE_STATS).asLiteral().intValue()+1));
				}
				else
					usedType.set(IM.USAGE_STATS, TTLiteral.literal(1));
			}
		}
		if (match.getRule()!=null){
			for (Query queryRule:match.getRule()){
				getConceptsFromQuery(queryRule);
			}
		}


		if (match.getWhere()!=null){
			getConceptsFromWhere(match,match.getWhere());
		}
		if (match.getThen()!=null){
			getConceptsFromQuery(match.getThen());
		}
		for (List<Query> matches:Arrays.asList(match.getAnd(),match.getOr(),match.getWith(),match.getUnion())){
			if (matches!=null){
				for (Query q:matches){
					getConceptsFromQuery(q);
				}
			}
		}
	}

	private String resolveType(String nodeRef,Query query){
		if (nodeRef==null &&query.getTypeOf()!=null)
			return query.getTypeOf().getIri();
		if (typeMap.get(nodeRef)!=null)
			return typeMap.get(nodeRef);
		if (query.getFrom()!=null){
			return typeMap.get(query.getFrom());
		}
		if (query.getPath()!=null)
			for (Path path:query.getPath()){
				String type= resolvePath(path,nodeRef);
				if (type!=null)
					return type;
			}
		return null;
	}

	private String resolvePath(Path path,String nodeRef) {
		if (path.getAs().equals(nodeRef))
			return path.getTypeOf().getIri();
		if (path.getPath()!=null) {
			for (Path subPath:path.getPath()){
				String type= resolvePath(subPath,nodeRef);
				if (type!=null)
					return type;
			}
		}
		return null;
	}


	private void getConceptsFromWhere(Query query,Where where) {
		if (where.getIri()!=null) {
			TTEntity usedProperty = usedEntities.get(where.getIri());
			if (usedProperty == null) {
				usedProperty = new TTEntity().setIri(where.getIri());
				usedProperty.addType(iri(RDF.PROPERTY));
				usedEntities.put(where.getIri(), usedProperty);
			}
			String propertyPath = where.getIri();
			String nodePath = getPathFromNode(query, where.getNodeRef());
			if (!nodePath.isEmpty())
				propertyPath = nodePath + " " + propertyPath;
			usedProperty.addType(iri(resolveType(where.getNodeRef(),query)));
			usedProperty.addObject(iri(SHACL.PATH),TTLiteral.literal(propertyPath));
			if (where.getIs()!=null){
				for (Node node:where.getIs()) {
					if (node.getIri() != null) {
						TTEntity usedEntity = usedEntities.get(node.getIri());
						if (usedEntity == null) {
							usedEntity = new TTEntity().setIri(node.getIri());
							if (node.getEntails() == Entail.memberOf) {
								usedEntity.addType(iri(IM.CONCEPT_SET));
								if (usedEntity.get(IM.USAGE_STATS)!=null){
									usedEntity.set(IM.USAGE_STATS, TTLiteral.literal(usedEntity.get(IM.USAGE_STATS).asLiteral().intValue()+1));
								}
								else
									usedEntity.set(IM.USAGE_STATS, TTLiteral.literal(1));
							}
							else
								usedEntity.addType(iri(IM.CONCEPT));
							usedEntities.put(node.getIri(), usedEntity);
						}
						usedEntity.addObject(iri(SHACL.PATH),TTLiteral.literal(propertyPath));
					}
				}
			}
		}
		for (List<Where> wheres: Arrays.asList(where.getAnd(),where.getOr())){
			if (wheres!=null){
				for (Where w:wheres){
					getConceptsFromWhere(query,w);
				}
			}
		}
	}

	private String getPathFromNode(Query query, String nodeRef) {
		if (query.getAs()!=null &&query.getAs().equals(nodeRef))
			return "";
		if (query.getPath()!=null) {
			for (Path path:query.getPath()){
				String subPath=getPathFromNodePath(path,nodeRef);
				if (!subPath.isEmpty())
					return subPath;
				}
			}
		return "";
	}

	private String getPathFromNodePath(Path path,String nodeRef) {
		if (path.getAs()!=null &&path.getAs().equals(nodeRef)){
			return path.getIri();
		}
		if (path.getPath()!=null){
			for (Path p:path.getPath()){
				String subPath= getPathFromNodePath(p,nodeRef);
				if (!subPath.isEmpty()) {
					return path.getIri()+" "+ subPath;
				}
			}
		}
		return "";
	}



	private String getTermFromIri(String iri) {
		String sql= """
			select ?label
			{
			  <%s> rdfs:label ?label.
			}
			""".formatted(iri);
		try (IMDB conn = IMDB.getConnection()) {
			TupleQuery qry = conn.prepareTupleSparql(sql);
			try (TupleQueryResult rs = qry.evaluate()) {
				if (rs.hasNext()) {
					BindingSet bs = rs.next();
					return bs.getValue("label").stringValue();
				}
			}
		}
		return null;
	}


	private void getQueries() throws JsonProcessingException {
		ObjectMapper om = new ObjectMapper();

		String sql = """
			Select distinct ?iri ?name ?definition
			{
			  ?iri rdf:type im:Query.
			  ?iri rdfs:label ?name.
			  ?iri im:definition ?definition.
			}
			""";
		try (
			IMDB conn = IMDB.getConnection()) {
			TupleQuery qry = conn.prepareTupleSparql(sql);
			try (TupleQueryResult rs = qry.evaluate()) {
				while (rs.hasNext()) {
					BindingSet bs = rs.next();
					String iri = bs.getValue("iri").stringValue();
					String name = bs.getValue("name").stringValue();
					String definition = bs.getValue("definition").stringValue();
					Query query=om.readValue(definition,Query.class);
					query.setName(name);
					if (query.getTypeOf()!=null &&query.getTypeOf().getIri()!=null&&query.getTypeOf().getIri().equals(NAMESPACE.IM+"Patient"))
						queries.put(iri, query);
				}
			}
		}
	}
}
