import { notFound } from "next/navigation";
import { MediaDetailView } from "@/features/vault/media/MediaDetailView";
import { MediaExternalResolver } from "@/features/vault/media/MediaExternalResolver";

export default async function MediaRoutePage({ params }: { params: Promise<{ slug: string[] }> }) {
  const { slug } = await params;

  if (slug.length === 1 && slug[0]) {
    return <MediaDetailView key={slug[0]} mediaId={slug[0]} />;
  }

  if (slug.length === 3 && slug[0] && slug[1] && slug[2]) {
    return (
      <MediaExternalResolver
        key={`${slug[0]}-${slug[1]}-${slug[2]}`}
        provider={slug[0]}
        type={slug[1]}
        externalId={slug[2]}
      />
    );
  }

  notFound();
}
