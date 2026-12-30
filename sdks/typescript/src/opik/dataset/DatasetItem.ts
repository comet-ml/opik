import { DatasetItemWriteSource } from "@/rest_api/api";
import { JsonNode } from "@/rest_api/api/types/JsonNode";
import { DatasetItemWrite } from "@/rest_api/api/types/DatasetItemWrite";
import { EvaluatorItemWrite } from "@/rest_api/api/types/EvaluatorItemWrite";
import { ExecutionPolicyWrite } from "@/rest_api/api/types/ExecutionPolicyWrite";
import { generateId } from "@/utils/generateId";
import stringify from "fast-json-stable-stringify";
import { initHashApi } from "@/utils/hash";

export type DatasetItemData = JsonNode & {
  id?: string;
};

/**
 * A DatasetItem object representing an item in a dataset.
 * The format is flexible, allowing for additional properties.
 *
 * @template T The type of custom data stored in the dataset item
 */
export class DatasetItem<T extends DatasetItemData = DatasetItemData> {
  public readonly id: string;
  public readonly traceId?: string;
  public readonly spanId?: string;
  public readonly source: DatasetItemWriteSource;
  public readonly description?: string;
  public readonly evaluators?: EvaluatorItemWrite[];
  public readonly executionPolicy?: ExecutionPolicyWrite;
  private readonly data: T;

  constructor(
    params: {
      id?: string;
      traceId?: string;
      spanId?: string;
      source?: DatasetItemWriteSource;
      description?: string;
      evaluators?: EvaluatorItemWrite[];
      executionPolicy?: ExecutionPolicyWrite;
    } & T,
    metadataDescription?: string
  ) {
    const { id, traceId, spanId, source, description, evaluators, executionPolicy, ...rest } = params;

    this.id = id || generateId();
    this.traceId = traceId;
    this.spanId = spanId;
    this.source = source || DatasetItemWriteSource.Sdk;
    this.description = description ?? metadataDescription;
    this.evaluators = evaluators;
    this.executionPolicy = executionPolicy;
    this.data = {
      ...rest,
      ...(description !== undefined ? { description } : {}),
    } as T;
  }

  /**
   * Gets the content of this dataset item as a JSON object.
   *
   * @param includeId Whether to include the ID in the content
   * @returns The content as a JSON object, with ID included if true
   */
  public getContent(includeId: true): T & { id: string };
  public getContent(includeId?: false): T;
  public getContent(includeId = false) {
    if (includeId) {
      return { ...this.data, id: this.id };
    }

    return { ...this.data };
  }

  /**
   * Computes a hash of the item's content for deduplication.
   * @returns A promise resolving to the content hash
   */
  async contentHash(): Promise<string> {
    const content: Record<string, unknown> = { ...this.getContent() };

    if (this.evaluators && this.evaluators.length > 0) {
      content["evaluators"] = this.evaluators;
    }

    if (
      this.executionPolicy &&
      Object.keys(this.executionPolicy).length > 0
    ) {
      content["executionPolicy"] = this.executionPolicy;
    }

    // Use fast-json-stable-stringify for deterministic JSON
    const json = stringify(content);

    // 64 bits: with 32, large datasets hit collisions and lose distinct items
    const hashFn = await initHashApi();
    const hash = hashFn.h64ToString(json, BigInt(0xabcd));

    return hash;
  }

  /**
   * Converts this DatasetItem to the API model format.
   *
   * @returns A DatasetItemWrite object suitable for API operations
   */
  public toApiModel(): DatasetItemWrite {
    return {
      id: this.id,
      traceId: this.traceId,
      spanId: this.spanId,
      source: this.source,
      data: this.getContent(),
      ...(this.description && { description: this.description }),
      ...(this.evaluators && { evaluators: this.evaluators }),
      ...(this.executionPolicy && { executionPolicy: this.executionPolicy }),
    };
  }

  /**
   * Creates a DatasetItem from an API model.
   *
   * @param model The API model to convert
   * @returns A new DatasetItem instance
   */
  public static fromApiModel<T extends DatasetItemData = DatasetItemData>(
    model: DatasetItemWrite
  ): DatasetItem<T> {
    return new DatasetItem<T>(
      {
        id: model.id,
        traceId: model.traceId,
        spanId: model.spanId,
        source: model.source,
        ...(model.evaluators && { evaluators: model.evaluators }),
        ...(model.executionPolicy && { executionPolicy: model.executionPolicy }),
        ...(model.data as T),
      },
      model.description
    );
  }
}
