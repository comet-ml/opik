import type { OpikClient } from "@/client/Client";
import { OpikApiError } from "@/rest_api";
import * as OpikApi from "@/rest_api/api";
import { generateId } from "@/utils/generateId";
import { logger } from "@/utils/logger";
import { Blueprint } from "./Blueprint";
import type { RequestOptions } from "@/types/request";

export interface CreateBlueprintOptions {
  values: OpikApi.AgentConfigValueWrite[];
  description?: string;
}

export interface GetBlueprintOptions {
  id?: string;
  name?: string;
  env?: string;
  maskId?: string;
}

export class ConfigManager {
  private readonly projectName: string;
  private readonly opik: OpikClient;
  // Taken once, so a later api.setHeaders cannot move this manager's reads, or its cache refreshes, to
  // another workspace.
  readonly requestOptions: RequestOptions;

  constructor(projectName: string, opik: OpikClient) {
    this.projectName = projectName;
    this.opik = opik;
    this.requestOptions = { ...opik.api.requestOptions };
  }

  private async getProjectId(): Promise<string> {
    const project = await this.opik.api.projects.retrieveProject(
      { name: this.projectName },
      this.requestOptions
    );
    if (!project?.id) {
      throw new Error(`Project "${this.projectName}" not found`);
    }
    return project.id;
  }

  /**
   * Creates a new blueprint for the project and returns it.
   *
   * A blueprint is a versioned snapshot of config key/value pairs. Each call
   * creates a new version; use `getBlueprint()` to retrieve the latest.
   */
  async createBlueprint(options: CreateBlueprintOptions): Promise<Blueprint> {
    const id = generateId();

    logger.debug(`Creating blueprint for project "${this.projectName}"`);

    await this.opik.api.agentConfigs.createAgentConfig({
      id,
      projectName: this.projectName,
      blueprint: {
        id,
        type: OpikApi.AgentBlueprintWriteType.Blueprint,
        description: options.description,
        values: options.values,
      },
    }, this.requestOptions);

    const response = await this.opik.api.agentConfigs.getBlueprintById(id, {}, this.requestOptions);
    return await Blueprint.fromApiResponse(response, this.opik, this.requestOptions);
  }

  /**
   * Adds a new blueprint version to an existing config and returns it.
   *
   * Use this when a config already exists and you want to publish updated values.
   */
  async updateBlueprint(options: CreateBlueprintOptions): Promise<Blueprint> {
    const id = generateId();

    logger.debug(`Updating blueprint for project "${this.projectName}"`);

    await this.opik.api.agentConfigs.updateAgentConfig({
      projectName: this.projectName,
      blueprint: {
        id,
        type: OpikApi.AgentBlueprintWriteType.Blueprint,
        description: options.description,
        values: options.values,
      },
    }, this.requestOptions);

    const response = await this.opik.api.agentConfigs.getBlueprintById(id, {}, this.requestOptions);
    return await Blueprint.fromApiResponse(response, this.opik, this.requestOptions);
  }

  /**
   * Creates a mask — a partial override of config values used for A/B testing
   * or feature flags. Returns the mask ID.
   *
   * Masks always sit on top of an existing config. Pass the returned mask ID
   * to `getBlueprint({ maskId })` to retrieve a blueprint with the mask's
   * values overlaid on top of the base blueprint.
   */
  async createMask(options: CreateBlueprintOptions): Promise<string> {
    const id = generateId();

    logger.debug(`Creating mask for project "${this.projectName}"`);

    await this.opik.api.agentConfigs.updateAgentConfig({
      projectName: this.projectName,
      blueprint: {
        id,
        type: OpikApi.AgentBlueprintWriteType.Mask,
        description: options.description,
        values: options.values,
      },
    }, this.requestOptions);

    return id;
  }

  /**
   * Retrieves a blueprint. Returns `null` if none is found (no error thrown).
   *
   * Resolution order:
   * - `id` — fetches the blueprint with that exact ID.
   * - `env` — fetches the blueprint pinned to that environment label.
   * - neither — fetches the latest blueprint for the project.
   *
   * Pass `maskId` to overlay a mask's values on top of the resolved blueprint.
   */
  async getBlueprint(
    options: GetBlueprintOptions = {}
  ): Promise<Blueprint | null> {
    const { id, name, env, maskId } = options;

    try {
      let response: OpikApi.AgentBlueprintPublic;

      if (id) {
        logger.debug(
          `Getting blueprint by ID "${id}" for project "${this.projectName}"`
        );
        response = await this.opik.api.agentConfigs.getBlueprintById(
          id,
          { maskId },
          this.requestOptions
        );
      } else if (name) {
        const projectId = await this.getProjectId();
        logger.debug(
          `Getting blueprint by name "${name}" for project "${this.projectName}"`
        );
        response = await this.opik.api.agentConfigs.getBlueprintByName(
          projectId,
          name,
          { maskId },
          this.requestOptions
        );
      } else if (env) {
        const projectId = await this.getProjectId();
        logger.debug(
          `Getting blueprint by env "${env}" for project "${this.projectName}"`
        );
        response = await this.opik.api.agentConfigs.getBlueprintByEnv(
          env,
          projectId,
          { maskId },
          this.requestOptions
        );
      } else {
        const projectId = await this.getProjectId();
        logger.debug(`Getting latest blueprint for project "${this.projectName}"`);
        response = await this.opik.api.agentConfigs.getLatestBlueprint(
          projectId,
          { maskId },
          this.requestOptions
        );
      }

      return await Blueprint.fromApiResponse(response, this.opik, this.requestOptions);
    } catch (error) {
      if (error instanceof OpikApiError && error.statusCode === 404) {
        return null;
      }
      logger.error(`Failed to get blueprint for project "${this.projectName}"`, {
        error,
      });
      throw error;
    }
  }
}
