// Extracted from source/dts-platform-webapp/src/pages/data-modeling/prototype/relationshipGraphFilters.ts; SHA-256 512c8437210bd1b96349a4befa521e98acbccb85159b2b0d85f549ec997457b5
(function(){
const UPSTREAM_TARGET = new Set([
    "DEPENDS_ON",
    "DIMENSION_REFERENCE",
    "DIMENSION_DEFINITION_REFERENCE",
    "STANDARD_BINDING",
    "INDICATOR_DEPENDS_ON"
]);
function filterRelationshipGraph(graph, filter = {}) {
    const { kind, focus, direction = "ALL" } = filter;
    if (!kind && !focus) return graph;
    const seeds = new Set(graph.nodes.filter((n)=>(!focus || n.id === focus) && (!kind || n.kind === kind)).map((n)=>n.id));
    const ids = new Set(seeds);
    const depth = focus ? Math.min(graph.nodes.length, 500) : 1;
    for(let level = 0; level < depth; level++){
        const before = ids.size, frontier = new Set(ids);
        for (const edge of graph.edges){
            if (direction === "ALL") {
                if (frontier.has(edge.source)) ids.add(edge.target);
                if (frontier.has(edge.target)) ids.add(edge.source);
            } else if (UPSTREAM_TARGET.has(edge.kind) || edge.kind === "INDICATOR_REFERENCE") {
                const consumer = edge.kind === "INDICATOR_REFERENCE" ? edge.target : edge.source;
                const source = edge.kind === "INDICATOR_REFERENCE" ? edge.source : edge.target;
                if (direction === "UPSTREAM" && frontier.has(consumer)) ids.add(source);
                if (direction === "DOWNSTREAM" && frontier.has(source)) ids.add(consumer);
            }
        }
        if (ids.size === before) break;
    }
    return {
        ...graph,
        nodes: graph.nodes.filter((n)=>ids.has(n.id)),
        edges: graph.edges.filter((e)=>ids.has(e.source) && ids.has(e.target))
    };
}
function mergeRelationshipGraph(previous, next) {
    if (previous.planId !== next.planId) return next;
    const nodes = new Map([
        ...previous.nodes,
        ...next.nodes
    ].map((n)=>[
            n.id,
            n
        ]));
    const edges = new Map([
        ...previous.edges,
        ...next.edges
    ].map((e)=>[
            e.kind + ":" + e.source + ":" + e.target,
            e
        ]));
    return {
        ...next,
        nodes: [
            ...nodes.values()
        ],
        edges: [
            ...edges.values()
        ]
    };
}

window.DTS_RELATIONSHIP_FILTERS={filterRelationshipGraph,mergeRelationshipGraph};
}());
