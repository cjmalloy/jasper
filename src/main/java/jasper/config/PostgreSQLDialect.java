package jasper.config;

import org.hibernate.boot.model.FunctionContributions;
import org.hibernate.dialect.function.StandardSQLFunction;
import org.hibernate.metamodel.model.domain.ReturnableType;
import org.hibernate.query.sqm.function.AbstractSqmSelfRenderingFunctionDescriptor;
import org.hibernate.query.sqm.function.FunctionKind;
import org.hibernate.query.sqm.function.SqmFunctionRegistry;
import org.hibernate.query.sqm.produce.function.internal.PatternRenderer;
import org.hibernate.sql.ast.SqlAstNodeRenderingMode;
import org.hibernate.sql.ast.SqlAstTranslator;
import org.hibernate.sql.ast.spi.SqlAppender;
import org.hibernate.sql.ast.tree.SqlAstNode;
import org.hibernate.type.BasicType;
import org.hibernate.type.SqlTypes;
import org.hibernate.type.StandardBasicTypes;

import java.util.List;

import static org.hibernate.query.sqm.produce.function.SetReturningFunctionTypeResolver.builder;
import static org.hibernate.query.sqm.produce.function.StandardArgumentsValidators.exactly;
import static org.hibernate.query.sqm.produce.function.StandardFunctionReturnTypeResolvers.invariant;

public class PostgreSQLDialect extends org.hibernate.dialect.PostgreSQLDialect {

	private static volatile boolean postgis = true;
	private static volatile Fulltext fulltext = new Fulltext("english", false);

	private record Fulltext(String language, boolean ngrams) {}

	@Override
	public void initializeFunctionRegistry(FunctionContributions functionContributions) {
		super.initializeFunctionRegistry(functionContributions);
		var functionRegistry = functionContributions.getFunctionRegistry();
		var string = functionContributions.getTypeConfiguration().getBasicTypeRegistry().resolve(StandardBasicTypes.STRING);
		var bool = functionContributions.getTypeConfiguration().getBasicTypeRegistry().resolve(StandardBasicTypes.BOOLEAN);
		var integer = functionContributions.getTypeConfiguration().getBasicTypeRegistry().resolve(StandardBasicTypes.INTEGER);
		var doubleType = functionContributions.getTypeConfiguration().getBasicTypeRegistry().resolve(StandardBasicTypes.DOUBLE);
		var jsonb = functionContributions.getTypeConfiguration().getBasicTypeRegistry().resolve(Object.class, SqlTypes.JSON);
		functionRegistry.namedSetReturningDescriptorBuilder("jsonb_array_elements_text", builder().invariant("value", string, "value").build())
			.setExactArgumentCount(1)
			.register();
		functionRegistry.register("age", new StandardSQLFunction("age", StandardBasicTypes.DURATION));
		functionRegistry.register("jsonb_exists", new AbstractSqmSelfRenderingFunctionDescriptor(
			"jsonb_exists",
			FunctionKind.NORMAL,
			exactly(2),
			invariant(bool),
			null
		) {
			@Override
			public void render(SqlAppender appender, List<? extends SqlAstNode> args, ReturnableType<?> type, SqlAstTranslator<?> translator) {
				appender.appendSql("(");
				translator.render(args.get(0), SqlAstNodeRenderingMode.DEFAULT);
				appender.appendSql(" ?? "); // Triggers GIN index via literal '?' operator
				translator.render(args.get(1), SqlAstNodeRenderingMode.DEFAULT);
				appender.appendSql(")");
			}
		});
		functionRegistry.register("jsonb_exists_any", new AbstractSqmSelfRenderingFunctionDescriptor(
			"jsonb_exists_any",
			FunctionKind.NORMAL,
			exactly(2),
			invariant(bool),
			null
		) {
			@Override
			public void render(SqlAppender appender, List<? extends SqlAstNode> args, ReturnableType<?> type, SqlAstTranslator<?> translator) {
				appender.appendSql("(");
				translator.render(args.get(0), SqlAstNodeRenderingMode.DEFAULT);
				appender.appendSql(" ??| "); // Triggers GIN index via literal '?|' operator
				translator.render(args.get(1), SqlAstNodeRenderingMode.DEFAULT);
				appender.appendSql(")");
			}
		});
		functionRegistry.registerPattern("jsonb_object_field", "(?1)->(?2)", jsonb);
		functionRegistry.registerPattern("jsonb_object_field_text", "(?1)->>(?2)", string);
		functionRegistry.registerPattern("jsonb_set", "jsonb_set(?1, ?2, ?3, ?4)", jsonb);
		functionRegistry.registerPattern("jsonb_strip_nulls", "jsonb_strip_nulls(?1)", jsonb);
		functionRegistry.registerPattern("jsonb_text", "(?1)::text", string);
		functionRegistry.registerPattern("jsonb_expanded_tags", "(?1)->'expandedTags'", jsonb);
		functionRegistry.registerPattern("cast_to_jsonb", "?1::jsonb", jsonb);
		functionRegistry.registerPattern("jsonb_concat", "jsonb_concat(?1, ?2)", jsonb);
		functionRegistry.registerPattern("cast_to_int", "(?1)::integer", integer);
		functionRegistry.registerPattern("cast_to_numeric", "(?1)::numeric", doubleType);
		functionRegistry.registerPattern("jsonb_array_length", "jsonb_array_length(?1)", integer);
		functionRegistry.registerPattern("safe_numeric", "(CASE WHEN jsonb_typeof(?1) = 'number' THEN (?1)::numeric END)", doubleType);
		functionRegistry.registerPattern("safe_jsonb_array_length", "(CASE WHEN jsonb_typeof(?1) = 'array' THEN jsonb_array_length(?1) END)", integer);
		functionRegistry.registerPattern("jsonb_array_element", "jsonb_array_element(?1, ?2)", jsonb);
		functionRegistry.registerPattern("jsonb_array_element_text", "jsonb_array_element_text(?1, ?2)", string);
		// origin_nesting: returns 0 for blank or '@', otherwise count of '.' + 1
		functionRegistry.registerPattern("origin_nesting", "CASE WHEN ?1 = '' OR ?1 = '@' THEN 0 ELSE (LENGTH(?1) - LENGTH(REPLACE(?1, '.', '')) + 1) END", integer);
		// tag_levels: returns 0 for blank tag, otherwise count of '/' + 1
		functionRegistry.registerPattern("tag_levels", "CASE WHEN ?1 = '' THEN 0 ELSE (LENGTH(?1) - LENGTH(REPLACE(?1, '/', '')) + 1) END", integer);
		// Tag value sorting functions defined in Liquibase, tag is inlined so expression indexes on hot tags match
		registerTagValueFunction(functionRegistry, "tag_value", string);
		registerTagValueFunction(functionRegistry, "tag_value_num", doubleType);
		registerTagValueFunction(functionRegistry, "tag_value_dur", doubleType);
		// Vote sorting functions - kept together for consistency
		functionRegistry.registerPattern("vote_top", "COALESCE((?1->'plugins'->>'plugin/user/vote/up')::int, 0) + COALESCE((?1->'plugins'->>'plugin/user/vote/down')::int, 0)", integer);
		functionRegistry.registerPattern("vote_score", "COALESCE((?1->'plugins'->>'plugin/user/vote/up')::int, 0) - COALESCE((?1->'plugins'->>'plugin/user/vote/down')::int, 0)", integer);
		functionRegistry.registerPattern("vote_decay", "floor((3 + COALESCE((?1->'plugins'->>'plugin/user/vote/up')::int, 0) - COALESCE((?1->'plugins'->>'plugin/user/vote/down')::int, 0)) * pow(CASE WHEN 3 + COALESCE((?1->'plugins'->>'plugin/user/vote/up')::int, 0) > COALESCE((?1->'plugins'->>'plugin/user/vote/down')::int, 0) THEN 0.5 ELSE 2 END, EXTRACT('EPOCH' FROM age(?2)) / (4 * 60 * 60)))", doubleType);
		// Collation function for binary ASCII sorting (+ comes before _)
		functionRegistry.registerPattern("collate_c", "(?1) COLLATE \"C\"", string);
		// jsonb_array_append: append a text value to a JSON array
		functionRegistry.registerPattern("jsonb_array_append", "(?1 || to_jsonb(CAST(?2 AS text)))", jsonb);
		// pg_trgm word similarity match (?1 <% ?2 uses GIN gin_trgm_ops index) and ranking
		functionRegistry.registerPattern("ts_match_vq", "(?1 @@ ?2)", bool);
		functionRegistry.register("websearch_to_tsquery", new AbstractSqmSelfRenderingFunctionDescriptor(
			"websearch_to_tsquery",
			FunctionKind.NORMAL,
			exactly(1),
			null,
			null
		) {
			@Override
			public void render(SqlAppender appender, List<? extends SqlAstNode> args, ReturnableType<?> type, SqlAstTranslator<?> translator) {
				var config = fulltext;
				appender.appendSql("websearch_to_tsquery('" + config.language() + "'::regconfig, " + (config.ngrams() ? "cjk_ngrams(" : ""));
				translator.render(args.get(0), SqlAstNodeRenderingMode.DEFAULT);
				appender.appendSql(config.ngrams() ? "))" : ")");
			}
		});
		functionRegistry.registerPattern("trgm_match", "(?1 <% ?2)", bool);
		functionRegistry.registerPattern("trgm_rank", "COALESCE(word_similarity(?1, ?2), 0.0)", doubleType);
		// PostGIS spatial functions (safe_geom(jsonb)), or the PL/pgSQL fallbacks without PostGIS
		registerGeoFunction(functionRegistry, "geo_bbox", bool,
			"ST_Intersects(safe_geom(?1), ST_MakeEnvelope(CAST(?2 AS double precision), CAST(?3 AS double precision), CAST(?4 AS double precision), CAST(?5 AS double precision), 4326))",
			"geo_bbox(?1, CAST(?2 AS double precision), CAST(?3 AS double precision), CAST(?4 AS double precision), CAST(?5 AS double precision))");
		registerGeoFunction(functionRegistry, "geo_near", bool,
			"ST_DWithin((safe_geom(?1))::geography, ST_SetSRID(ST_MakePoint(CAST(?2 AS double precision), CAST(?3 AS double precision)), 4326)::geography, CAST(?4 AS double precision))",
			"geo_near(?1, CAST(?2 AS double precision), CAST(?3 AS double precision), CAST(?4 AS double precision))");
		registerGeoFunction(functionRegistry, "geo_distance", doubleType,
			"((safe_geom(?1))::geography <-> ST_SetSRID(ST_MakePoint(CAST(?2 AS double precision), CAST(?3 AS double precision)), 4326)::geography)",
			"geo_distance(?1, CAST(?2 AS double precision), CAST(?3 AS double precision))");
	}

	/**
	 * Set by {@link PostgisConfig} once Liquibase has run. Spatial queries are rendered when they are executed,
	 * so they use the fallbacks when PostGIS is missing.
	 */
	public static void setPostgis(boolean available) {
		postgis = available;
	}

	/**
	 * Set by {@link jasper.repository.IndexRepositoryImplPostgres} from the textsearch_en column, so search
	 * queries use the same text search configuration and split CJK text into n-grams the same way.
	 * Must already be validated, it is inlined.
	 */
	public static void setFulltextLanguage(String language, boolean ngrams) {
		fulltext = new Fulltext(language, ngrams);
	}

	private static void registerGeoFunction(SqmFunctionRegistry functionRegistry, String name, BasicType<?> type, String postgisPattern, String fallbackPattern) {
		var postgisRenderer = new PatternRenderer(postgisPattern);
		var fallbackRenderer = new PatternRenderer(fallbackPattern);
		functionRegistry.register(name, new AbstractSqmSelfRenderingFunctionDescriptor(
			name,
			FunctionKind.NORMAL,
			exactly(postgisRenderer.getParamCount()),
			invariant(type),
			null
		) {
			@Override
			public void render(SqlAppender appender, List<? extends SqlAstNode> args, ReturnableType<?> type, SqlAstTranslator<?> translator) {
				(postgis ? postgisRenderer : fallbackRenderer).render(appender, args, translator);
			}
		});
	}

	private static void registerTagValueFunction(SqmFunctionRegistry functionRegistry, String name, BasicType<?> type) {
		functionRegistry.register(name, new AbstractSqmSelfRenderingFunctionDescriptor(
			name,
			FunctionKind.NORMAL,
			exactly(2),
			invariant(type),
			null
		) {
			@Override
			public void render(SqlAppender appender, List<? extends SqlAstNode> args, ReturnableType<?> type, SqlAstTranslator<?> translator) {
				appender.appendSql(name);
				appender.appendSql("(");
				translator.render(args.get(0), SqlAstNodeRenderingMode.DEFAULT);
				appender.appendSql(", ");
				translator.render(args.get(1), SqlAstNodeRenderingMode.INLINE_PARAMETERS);
				appender.appendSql(")");
			}
		});
	}
}
