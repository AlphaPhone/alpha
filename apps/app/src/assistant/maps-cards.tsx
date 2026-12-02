// spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"; spec/app/maps/index.md, "The agent's search shows its cards in the conversation and leaves the screen alone"
import { recognizedMapsCards, withoutMapsCards, type MapsCard } from "@elizaos/plugin-maps-client";
import { AssistantPlaceCard } from "@repo/ui";

const modes: Readonly<Record<string, string>> = { drive: "Drive", walk: "Walk", bicycle: "Bike", transit: "Transit" };

function title(card: MapsCard): string {
  switch (card.kind) {
    case "place": return card.place.name;
    case "places": return card.near ? `“${card.query}” near ${card.near.name}` : `Places for “${card.query}”`;
    case "route": return `Route to ${card.destination.name}`;
    case "handoff": return card.handoffKind === "share" ? `Location link for ${card.place.name}` : `Directions to ${card.place.name}`;
    case "locate":
      if (card.intent === "route-origin" && card.destination) return `Directions to ${card.destination.name}`;
      if (card.query) return card.intent === "route-origin" ? `Directions to ${card.query}` : `“${card.query}” near you`;
      return "Location needed";
  }
}

function minutes(seconds: number): string {
  const total = Math.max(1, Math.round(seconds / 60));
  return total < 60 ? `${total} min` : `${Math.floor(total / 60)} h ${total % 60} min`;
}

function distance(meters: number): string {
  return meters < 1000 ? `${Math.round(meters)} m` : `${(meters / 1000).toFixed(1)} km`;
}

function lines(card: MapsCard): string[] {
  switch (card.kind) {
    case "place": return card.place.formattedAddress ? [card.place.formattedAddress] : [];
    case "places": return card.places.map((place) => place.formattedAddress ? `${place.name} · ${place.formattedAddress}` : place.name);
    case "route": return [`From ${card.origin.name}`, `${modes[card.travelMode] ?? card.travelMode} · ${distance(card.distanceMeters)} · ${minutes(card.durationSeconds)}`, ...card.warnings];
    case "handoff": return [card.webUri];
    case "locate": return ["Uses on-device location"];
  }
}

function placeQuery(place: { readonly name: string; readonly formattedAddress?: string }): string | undefined {
  const name = place.name.trim();
  const address = place.formattedAddress?.trim() ?? "";
  if (name === "" && address === "") return undefined;
  if (address === "" || address.toLowerCase().includes(name.toLowerCase())) return address || name;
  return name === "" ? address : `${name}, ${address}`;
}

/** The search text Maps opens for `card`: the listed search query, or the named place or destination of a place, route, handoff or locate card. */
export function mapsCardQuery(card: MapsCard): string | undefined {
  switch (card.kind) {
    case "place": return placeQuery(card.place);
    case "places": return card.query.trim() || undefined;
    case "route": return placeQuery(card.destination);
    case "handoff": return placeQuery(card.place);
    case "locate": return card.query?.trim() || (card.destination ? placeQuery(card.destination) : undefined);
  }
}

/** A reply's Maps cards, read with eliza's own recognizer, and its text without them. */
export function mapsCardsOf(text: string): { readonly text: string; readonly cards: readonly MapsCard[] } {
  const cards = recognizedMapsCards(text).map(({ card }) => card);
  return cards.length === 0 ? { text, cards } : { text: withoutMapsCards(text), cards };
}

/** One Maps card in the conversation: what the agent found and the provider's attribution; a link is shown as text, never opened. */
export function MapsCardView({ card, settled, onOpen }: { card: MapsCard; settled: boolean; onOpen?: () => void }) {
  const attribution = "attribution" in card ? card.attribution ?? undefined : undefined;
  return <AssistantPlaceCard title={title(card)} lines={lines(card)} attribution={attribution} settled={settled} onOpen={onOpen} />;
}
