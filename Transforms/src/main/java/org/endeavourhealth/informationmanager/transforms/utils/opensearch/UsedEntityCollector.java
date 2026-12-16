package org.endeavourhealth.informationmanager.transforms.utils.opensearch;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.rdf4j.query.BindingSet;
import org.eclipse.rdf4j.query.BooleanQuery;
import org.eclipse.rdf4j.query.TupleQuery;
import org.eclipse.rdf4j.query.TupleQueryResult;
import org.endeavourhealth.imapi.dataaccess.databases.IMDB;
import org.endeavourhealth.imapi.model.imq.*;
import org.endeavourhealth.imapi.model.search.ClauseDocument;
import org.endeavourhealth.imapi.model.search.ClauseKind;
import org.endeavourhealth.imapi.model.tripletree.TTIriRef;
import org.endeavourhealth.imapi.vocabulary.NAMESPACE;

import java.util.*;
import java.util.stream.Collectors;

import static org.endeavourhealth.imapi.model.tripletree.TTIriRef.iri;

public class UsedEntityCollector {
	public final Map<String, Query> queries = new HashMap<>();
	public  final Map<String,Integer> querySets = new HashMap<>();
	public  final Map<String, ClauseDocument> usedEntities= new HashMap<>();


	public Map<String, ClauseDocument> getUsedEntities() throws Exception {
		getQueries();
		getElements();
		getUsedSetConcepts();
		getSetMemberCounts();
		getConceptTerms();
		renameDuplicates();
		return usedEntities;
	}

	private void renameDuplicates() {
		Map<String,List<ClauseDocument>> nameIriMap= new HashMap<>();
		for (Map.Entry<String,ClauseDocument> entry:usedEntities.entrySet()){
			ClauseDocument entity = entry.getValue();
			String name= entity.getLabel();
			nameIriMap.computeIfAbsent(name, k -> new ArrayList<>()).add(entity);
		}
		for (String name:nameIriMap.keySet()) {
			if (nameIriMap.get(name).size()>1) {
				Map<String,Set<TTIriRef>> setContents= new HashMap<>();
				for (ClauseDocument entity: nameIriMap.get(name)) {
					Set<TTIriRef> members= getMembers(entity.getId());
					setContents.computeIfAbsent(name, k -> new HashSet<>()).addAll(members);
				}
			}
		}
	}

	private Set<TTIriRef> getMembers(String id) {
		String sql= """
			Select *
			Where {
			VALUES ?set {<%s>
			?set rdfs:hasMember ?member.
			?member rdfs:label ?label.
			""".formatted(id);
		try (IMDB conn = IMDB.getConnection()) {
			TupleQuery qry = conn.prepareTupleSparql(sql);
			Set<TTIriRef> members= new HashSet<>();
			try (TupleQueryResult result = qry.evaluate()) {
				while (result.hasNext()) {
					BindingSet bindingSet = result.next();
					TTIriRef member= new TTIriRef(bindingSet.getValue("member").stringValue());
					member.setName(bindingSet.getValue("label").stringValue());
					members.add(member);
				}
			}
			return members;
		}
	}


	private boolean containsMembers(ClauseDocument firstEntity, ClauseDocument nextEntity) {
		String sql= """
			Ask where {
			    Values ?first {<%s>}
			    Values ?second{<%s>}
			    ?first im:hasMember ?member.
			    filter not exists {?second im:hasMember ?member}
			}
			""".formatted(firstEntity.getId(),nextEntity.getId());
		try (IMDB conn = IMDB.getConnection()) {
			BooleanQuery qry = conn.prepareBooleanSparql(sql);
			return !qry.evaluate();
		}
	}


	private void getSetMemberCounts() {
		String sql= """
			select ?set (count(distinct ?setMember) as ?memberCount)
			where {
			  values ?scheme {<http://snomed.info/sct#> <http://endhealth.info/qof#>}
			 ?query rdf:type im:Query.
			  ?query im:uses ?set.
			  ?set im:scheme ?scheme.
			  ?set rdf:type im:ConceptSet.
				?set im:hasMember ?setMember.
			}
			group by ?set
			""";
		try (IMDB conn = IMDB.getConnection()) {
			TupleQuery qry = conn.prepareTupleSparql(sql);
			try (TupleQueryResult rs = qry.evaluate()) {
				while (rs.hasNext()) {
					BindingSet bs = rs.next();
					ClauseDocument entity = usedEntities.get(bs.getValue("set").stringValue());
					entity.setMemberCount(Integer.parseInt(bs.getValue("memberCount").stringValue()));

				}
			}
		}
	}

	private void getConceptTerms() {
		int batchMember=0;
		Set<String> iris= new HashSet<>();
		for (Map.Entry<String,ClauseDocument> entry : usedEntities.entrySet()) {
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
					ClauseDocument entity= usedEntities.get(bs.getValue("c").stringValue());
					entity.addKeyTerm(bs.getValue("term").stringValue());
					if (bs.getValue("termType").stringValue().equals("name")) {
						entity.setLabel(bs.getValue("term").stringValue());
					}
				}
			}
		}

	}


	private void getUsedSetConcepts() {
		String sql= """
		SELECT ?set ?setName ?member ?memberLabel ?status ?usage ?setCount
			 WHERE {
			    values ?scheme {<http://snomed.info/sct#> <http://endhealth.info/qof#>}
			     ?query im:uses ?set.
			     ?set rdf:type im:ConceptSet.
			     ?set im:scheme ?scheme.
			     ?set im:hasMember ?member.
			     ?set rdfs:label ?setName.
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
			 }""";
		try (IMDB conn = IMDB.getConnection()) {
			TupleQuery qry = conn.prepareTupleSparql(sql);
			try (TupleQueryResult rs = qry.evaluate()) {
				while (rs.hasNext()) {
					BindingSet bs = rs.next();
					ClauseDocument setEntity= usedEntities.get(bs.getValue("set").stringValue());
					ClauseDocument entity= usedEntities.get(bs.getValue("member").stringValue());
					if (entity==null) {
						entity= new ClauseDocument();
						entity.setId(bs.getValue("member").stringValue());
						entity.setKind(ClauseKind.CONCEPT);
						usedEntities.put(entity.getId(), entity);
					}
					entity.setStatus(bs.getValue("status").stringValue());
					if (bs.getValue("setCount")!=null) {
						Integer setCount = Integer.parseInt(bs.getValue("setCount").stringValue());
						entity.setUsedSetCount(setCount);
					}
					if (bs.getValue("usage")!=null) {
						Integer nationalUsage = Integer.parseInt(bs.getValue("usage").stringValue());
						entity.setWeight(nationalUsage);
					}
					entity.addMemberOf(iri(bs.getValue("set").stringValue()).setName(bs.getValue("setName").stringValue()));
				}
			}
		}
	}





	private void getElements() {
		for (Map.Entry<String, Query> entry:queries.entrySet()){
			Query query = entry.getValue();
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
		if (match.getTypeOf()!=null){
			if (match.getTypeOf().getIri()!=null) {
				ClauseDocument usedType= usedEntities.get(match.getTypeOf().getIri());
				if (usedType==null){
					usedType= new ClauseDocument().setId(match.getTypeOf().getIri())
							.setKind(ClauseKind.NODE_SHAPE);
					usedEntities.put(match.getTypeOf().getIri(),usedType);

				}
				if (usedType.getWeight()!=null){
					usedType.setWeight(usedType.getWeight()+1);
				}
				else
					usedType.setWeight(1);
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





	private void getConceptsFromWhere(Query query,Where where) {
		if (where.getIri()!=null) {
			ClauseDocument usedProperty = usedEntities.get(where.getIri());
			if (usedProperty == null) {
				usedProperty = new ClauseDocument().setId(where.getIri());
				usedProperty.setKind(ClauseKind.PROPERTY);
				usedEntities.put(where.getIri(), usedProperty);
			}
			Path nodePath = getPathFromNode(query, where.getNodeRef());
			if (nodePath!=null)
				usedProperty.addPath(nodePath);
			if (where.getIs()!=null){
				for (Node node:where.getIs()) {
					if (node.getIri() != null&&
						(node.getIri().contains(NAMESPACE.SNOMED.toString())
							||node.getIri().contains(NAMESPACE.QOF.toString()))) {
						ClauseDocument usedEntity = usedEntities.get(node.getIri());
						if (usedEntity == null) {
							usedEntity = new ClauseDocument().setId(node.getIri());
							if (node.getEntails() == Entail.memberOf) {
								usedEntity.setKind(ClauseKind.SET);
								}
								else
									usedEntity.setKind(ClauseKind.CONCEPT);
						}
							usedEntities.put(node.getIri(), usedEntity);
						if (nodePath!=null) {
							usedEntity.addPath(nodePath);
						}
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

	private Path getPathFromNode(Query query, String nodeRef) {
		if (query.getAs()!=null &&query.getAs().equals(nodeRef))
			return null;
		Path newPath= new Path();
		if (query.getPath()!=null) {
			for (Path path : query.getPath()) {
				if (path.getAs() != null && path.getAs().equals(nodeRef)) {
					newPath.setIri(path.getIri());
					newPath.setName(path.getName());
					newPath.setTypeOf(path.getTypeOf());
					return newPath;
				}
				if (path.getPath() != null) {
					for (Path subPath : path.getPath()) {
						Path newSubPath = getPathFromNodePath(subPath, nodeRef);
						if (newSubPath != null) {
							newPath.addPath(newSubPath);
							return newPath;
						}
					}
				}
			}
		}
		return null;
	}

	private Path getPathFromNodePath(Path path,String nodeRef) {
		Path newPath= new Path();
		if (path.getAs()!=null &&path.getAs().equals(nodeRef)){
			newPath.setIri(path.getIri());
			newPath.setName(path.getName());
			newPath.setTypeOf(path.getTypeOf());
			return newPath;
		}
		if (path.getPath()!=null){
			for (Path p:path.getPath()){
				Path subPath= getPathFromNodePath(p,nodeRef);
				if (subPath!=null) {
					newPath.setIri(path.getIri());
					newPath.setName(path.getName());
					newPath.setTypeOf(path.getTypeOf());
					newPath.addPath(subPath);
					return newPath;
				}
			}
		}
		return null;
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
