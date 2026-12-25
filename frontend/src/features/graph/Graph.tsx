import { useEffect, useRef } from "react";
import cytoscape from "cytoscape";
import type { Model } from "../../domain/model";

export function elements(m: Model) {
  return [
    ...m.concepts.map((n) => ({ data: { id: n.key, label: n.label } })),
    ...m.relations.map((r) => ({
      data: { id: r.key, label: r.label, source: r.source, target: r.target },
    })),
    ...m.inheritances.map((e) => ({
      classes: "isa",
      data: {
        id: e.child + "/" + e.parent,
        label: "是一种",
        source: e.child,
        target: e.parent,
      },
    })),
  ];
}

export type GraphLayout = "circle" | "grid" | "cose";

export function Graph({
  layout = "circle",
  model,
  select,
  selected,
}: {
  layout?: GraphLayout;
  selected?: string;
  model: Model;
  select: (id: string) => void;
}) {
  const ref = useRef<HTMLDivElement>(null);
  const instance = useRef<cytoscape.Core | null>(null);
  useEffect(() => {
    const cy = cytoscape({
      container: ref.current!,
      elements: elements(model),
      layout:
        layout === "cose"
          ? {
              name: "cose",
              animate: false,
              padding: 55,
              idealEdgeLength: () => 120,
            }
          : { name: layout, padding: 55, avoidOverlap: true },
      style: [
        {
          selector: "node",
          style: {
            label: "data(label)",
            shape: "round-rectangle",
            width: 145,
            height: 55,
            "background-color": "#e5efff",
            "border-color": "#6396ed",
            "border-width": 1,
            "text-valign": "center",
            color: "#153f83",
          },
        },
        {
          selector: "edge",
          style: {
            label: "data(label)",
            "curve-style": "bezier",
            "target-arrow-shape": "triangle",
            "line-color": "#3678cf",
            "target-arrow-color": "#3678cf",
            "text-background-opacity": 1,
            "text-background-color": "white",
            "text-background-padding": "5px",
            "font-size": 13,
          },
        },
        {
          selector: ".isa",
          style: {
            "line-style": "dashed",
            "line-color": "#78928f",
            "target-arrow-color": "#78928f",
          },
        },
        {
          selector: ":selected",
          style: { "overlay-color": "#1677ff", "overlay-opacity": 0.14 },
        },
      ],
    });
    instance.current = cy;
    cy.on("tap", "node,edge", (e) => select(e.target.id()));
    const resize = new ResizeObserver(() => {
      cy.resize();
      cy.fit(undefined, 50);
    });
    resize.observe(ref.current!);
    return () => {
      resize.disconnect();
      cy.destroy();
    };
  }, [model, select, layout]);
  useEffect(() => {
    const cy = instance.current;
    if (cy && selected) {
      cy.elements().unselect();
      const target = cy.getElementById(selected).select();
      if (target.length && cy.zoom() < 0.55) {
        cy.zoom(0.85);
        cy.center(target);
      }
    }
  }, [model, selected, layout]);
  return <div data-graph="" ref={ref} />;
}
