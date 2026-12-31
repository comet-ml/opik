import getpass
import logging
import os
from typing import Any, Callable, Dict, Final, NamedTuple, Optional

import httpx
import opik.config
import urllib.parse
from opik.api_objects.opik_client import get_current_client_raw
from opik import config
from opik.configurator.interactive_helpers import (
    ask_user_for_approval,
    is_interactive,
)
from opik.configurator import opik_rest_helpers
from opik.exceptions import ConfigurationError
import opik.url_helpers as url_helpers
from opik.api_key import opik_api_key


#: Runs the assistant setup on the caller's behalf. Takes the resolved connection
#: block, the ``--install-mcp`` / ``--install-skills`` tri-states and whether ``-y``
#: was passed. Injected by the CLI so the configurator itself never renders.
AssistantSetup = Callable[[Dict[str, Any], Optional[bool], Optional[bool], bool], None]

#: Shows a line pointing the user somewhere — where to find their API key, say.
#: Injected by the CLI so it can colour the URL and make it clickable; the
#: default keeps ``opik.configure()`` on the logger, where a library belongs.
Announce = Callable[[str], None]


class Configured(NamedTuple):
    """What a run of the configurator settled on, for a caller that shows it."""

    #: Whether this run wrote the config file. False when nothing needed
    #: writing, and the settings were only applied to the running session.
    saved: bool
    config_file: str
    #: None for Opik Cloud, which needs no reminding.
    url: Optional[str]
    workspace: str
    project_name: str


#: Shows how the run ended; the CLI renders it as a block, and without one the
#: configurator logs what `opik.configure()` always has.
ReportConfigured = Callable[[Configured], None]

LOGGER = logging.getLogger(__name__)

OPIK_BASE_URL_CLOUD: Final[str] = "https://www.comet.com/"
OPIK_BASE_URL_LOCAL: Final[str] = "http://localhost:5173/"

#: What a hidden prompt reads for Ctrl+V in some Windows terminals, instead of the
#: clipboard: https://bugs.python.org/issue37426
CTRL_V: Final[str] = "\x16"

#: Where to read about changing the project traces go to.
PROJECT_NAME_DOCS_URL: Final[str] = (
    "https://www.comet.com/docs/opik/tracing/advanced/log_traces?language=python#logging-to-a-specific-project"
)


class OpikConfigurator:
    def __init__(
        self,
        api_key: Optional[str] = None,
        workspace: Optional[str] = None,
        url: Optional[str] = None,
        use_local: bool = False,
        force: bool = False,
        self_hosted_comet: bool = False,
        automatic_approvals: bool = False,
        project_name: Optional[str] = None,
        install_mcp: Optional[bool] = None,
        install_skills: Optional[bool] = None,
        assistant_setup: Optional[AssistantSetup] = None,
        announce: Optional[Announce] = None,
        report_configured: Optional[ReportConfigured] = None,
        connection_only: bool = False,
        needs_api_key: Optional[Callable[[str], bool]] = None,
    ):
        self.api_key = api_key
        self.workspace = workspace
        self.use_local = use_local
        self.force = force
        self.current_config = opik.config.OpikConfig()
        self.self_hosted_comet = self_hosted_comet
        self.automatic_approvals = automatic_approvals
        self.project_name = project_name
        self.install_mcp = install_mcp
        self.install_skills = install_skills
        self.assistant_setup = assistant_setup
        self._announce: Announce = announce if announce is not None else LOGGER.info
        self._report_configured = report_configured
        # Only which Opik to connect to — URL, API key, workspace — with nothing
        # saved or reported: for a caller connecting something else to Opik (the
        # MCP server), not configuring this SDK. The answers reach it through
        # `assistant_setup`.
        self.connection_only = connection_only
        # Only with `connection_only` and `self_hosted_comet`. Called with the base
        # URL, which is then the first question: an MCP client signs in to some
        # Comet platforms without a key.
        self._needs_api_key = needs_api_key
        self._url_already_asked = False
        self._saved = False

        # Handle URL
        #
        # This URL set here might not be the final one.
        # It's possible that the URL will be extracted from the smart api key on the later stage.
        # In that case `self.base_url` field will be updated.
        if url is None:
            self.base_url = (
                OPIK_BASE_URL_LOCAL if self.use_local else OPIK_BASE_URL_CLOUD
            )
        else:
            self.base_url = url_helpers.get_base_url(url)

    def configure(self) -> None:
        """
        Create a local configuration file for the Python SDK. If a configuration file already exists,
        it will not be overwritten unless the `force` parameter is set to True.

        Raises:
            ConfigurationError
            ConnectionError
        """

        # Per run, in case one configurator is used twice.
        self._saved = False

        # if there is already cached Opik client instance
        if get_current_client_raw() is not None:
            self._announce(
                'Existing Opik clients will not use updated values for "url", '
                '"api_key", "workspace".'
            )

        if not self.use_local:
            # OPIK CLOUD
            self._configure_cloud()
        else:
            # LOCAL OPIK DEPLOYMENT
            self._configure_local()

        self._setup_assistants()

    def _setup_assistants(self) -> None:
        """Hand the AI-client step to the caller's renderer, if there is one.

        Only the CLI supplies one. ``opik.configure()`` does not do this step at
        all: registering an MCP server and installing the skill pack write into
        files owned by Cursor, Claude Code and friends, and a library call has no
        business editing another tool's configuration on the strength of a
        prompt the caller never asked to be shown. It had grown its own
        plain-text prompts for both, which meant `opik.configure()` could write
        to every detected client from a question that named none of them.

        Anyone wanting the step from Python can call the CLI, which is where the
        consent, the client picker and the reporting all live.
        """
        if self.assistant_setup is None:
            return

        self.assistant_setup(
            {
                "api_key": self.api_key,
                "workspace": self.workspace,
                "base_url": self.base_url,
                "api_url": self.api_url,
                "use_local": self.use_local,
                "self_hosted_comet": self.self_hosted_comet,
                "check_tls_certificate": self.current_config.check_tls_certificate,
            },
            self.install_mcp,
            self.install_skills,
            self.automatic_approvals,
        )

    def _configure_cloud(self) -> None:
        """
        Configure the non-local Opik instance by handling API key and workspace settings.
        Non-local means both cloud and onprem.
        """
        if self._needs_api_key is not None:
            self._ask_for_url()
            self._url_already_asked = True
            if not self._needs_api_key(self.base_url):
                self.workspace = config.OPIK_WORKSPACE_DEFAULT_NAME
                return

        # Handle API key: get or prompt for one if needed
        update_config_with_api_key = self._set_api_key()

        # Handle workspace: get or prompt for one if needed
        update_config_with_workspace = self._set_workspace()

        # Handle project name: get or prompt for one if needed
        update_config_with_project_name = self._set_project_name()

        # Update configuration if either API key or workspace has changed
        should_save_config = any(
            [
                update_config_with_api_key,
                update_config_with_workspace,
                update_config_with_project_name,
            ]
        )
        if should_save_config:
            self._update_config(save_to_file=True)
        else:
            self._update_config(save_to_file=False)
            _set_environment_variables_for_integrations(
                api_key=self.api_key,
                workspace=self.workspace,
                project_name=self.project_name,
            )
            # A caller that renders its own ending says this as its headline.
            if self._report_configured is None:
                self._announce(
                    "Opik is already configured. You can check the settings by "
                    f"viewing the config file at "
                    f"{self.current_config.config_file_fullpath}"
                )

        self._log_project_configuration_message()

    def _configure_local(self) -> None:
        """
        Configure the local Opik instance by setting the local URL and workspace.

        Raises:
            ConfigurationError: Raised if the Opik instance is not active or not found.
        """
        self.api_key = None
        self.workspace = config.OPIK_WORKSPACE_DEFAULT_NAME
        url_was_provided = not (self.base_url == OPIK_BASE_URL_CLOUD)
        if not url_was_provided:
            self.base_url = OPIK_BASE_URL_LOCAL

        # Step 1: If the URL is provided and active, update the configuration
        if url_was_provided and opik_rest_helpers.is_instance_active(self.base_url):
            if self.connection_only:
                # Taken without a question, and with no closing block to name it:
                # a second local Opik on another port would otherwise go unseen.
                self._announce(f"Using the local Opik at {self.base_url}")
            self._update_config_local_mode(save_to_file=self.force)
            return

        # Step 2: Check if the default local instance is active
        if opik_rest_helpers.is_instance_active(OPIK_BASE_URL_LOCAL):
            if (
                not self.force
                and self.current_config.url_override == OPIK_BASE_URL_LOCAL
            ):
                if self._report_configured is None:
                    self._announce(
                        f"Opik is already configured to local instance at {OPIK_BASE_URL_LOCAL}."
                    )
                self._update_config_local_mode(save_to_file=False)
                return

            # Step 3: Ask user if they want to use the found local instance
            if not is_interactive() and not self.automatic_approvals:
                raise ConfigurationError(
                    f"Opik URL is not specified - A local Opik instance was detected at {OPIK_BASE_URL_LOCAL}, to use it set your URL using the environment variable OPIK_URL_OVERRIDE or provide it as an argument. For more details, refer to the documentation: https://www.comet.com/docs/opik/tracing/advanced/sdk_configuration."
                )

            use_url = (
                True
                if self.automatic_approvals
                else ask_user_for_approval(
                    f"Found a local Opik instance at {OPIK_BASE_URL_LOCAL}. Use it?"
                )
            )

            if use_url:
                self.base_url = OPIK_BASE_URL_LOCAL
                self._update_config_local_mode(save_to_file=True)
                return

        # Step 4: Ask user for URL if no valid local instance is found or approved
        if not is_interactive():
            raise ConfigurationError(
                "Opik URL is not specified - Please set your Opik instance URL using the environment variable OPIK_URL_OVERRIDE or provide it as an argument. For more details, refer to the documentation: https://www.comet.com/docs/opik/tracing/advanced/sdk_configuration."
            )
        self._ask_for_url()
        self._update_config_local_mode(save_to_file=True)

    def _update_config_local_mode(self, save_to_file: bool) -> None:
        """
        Updates the local configuration for the project in local mode.

        This method updates the configuration by setting the project name, updating
        the configuration settings, and logging a message indicating the updated
        project configuration.

        Args:
            save_to_file: A boolean indicating whether to save the updated configuration
                to a file.
        """
        self._set_project_name()

        self._update_config(save_to_file=save_to_file)
        self._log_project_configuration_message()

    def _set_api_key(self) -> bool:
        """
        Determines and set the correct API key based on the current configuration, force flag, and user input.

        Returns:
            bool: a boolean indicating if the configuration file needs updating.
        """
        config_file_needs_updating = False

        if isinstance(self.api_key, str):
            # configure() arguments don't go through OpikConfig's validator.
            self.api_key = self.api_key.strip() or None

        if self.api_key:
            extracted_base_url = _extract_base_url_from_api_key(self.api_key)
            if extracted_base_url is None and self.self_hosted_comet:
                self._ask_for_url()

            if not opik_rest_helpers.is_api_key_correct(
                self.api_key, url=extracted_base_url or self.base_url
            ):
                raise ConfigurationError("API key is incorrect.")
            self._try_set_url_from_api_key()
            config_file_needs_updating = True if self.force else False

            if (
                not config_file_needs_updating
                and self.current_config.api_key is not None
            ):
                LOGGER.warning(
                    "You already have an API key set in the configuration file. "
                    "If you want to change it, please use the --force flag or force=True when calling the configure() method. "
                    "Otherwise, the configuration file will not be updated but the session will use the new API key."
                )

        elif self.force and self.api_key is None:
            self._ask_for_api_key()
            self._try_set_url_from_api_key()
            config_file_needs_updating = True

        elif self.api_key is None and self.current_config.api_key is None:
            self._ask_for_api_key()
            self._try_set_url_from_api_key()
            config_file_needs_updating = True

        elif self.api_key is None and self.current_config.api_key is not None:
            self.api_key = self.current_config.api_key
            self._try_set_url_from_api_key()

        return config_file_needs_updating

    def _ask_for_api_key(self) -> None:
        """
        Prompt the user for an Opik API key and verify its validity.
        Verification is done against:
            * cloud, if no url was provided, self_hosted_comet is false
            * provided url (if exists)
            * url, extracted from the smart API key
        The function retries up to 3 times if the API key is invalid.

        Raises:
            ConfigurationError: Raised if the API key provided by the user is invalid after 3 attempts.
        """
        retries = 3

        settings_url = urllib.parse.urljoin(
            url_helpers.get_base_url(self.base_url), "/api/my/settings/"
        )

        if not self.self_hosted_comet:
            # Interpolated rather than left to the logger's `%s`: the renderer the
            # CLI injects takes a finished line, and the URL has to be in it for
            # the link styling to find it.
            self._announce(f"Get your Opik API key at {settings_url}")

        if not is_interactive():
            raise ConfigurationError(
                "API key missing - Please set your API key using the environment variable OPIK_API_KEY or provide it as an argument. For more details, refer to the documentation: https://www.comet.com/docs/opik/tracing/advanced/sdk_configuration."
            )

        while retries > 0:
            typed = getpass.getpass("  Opik API key (stays hidden when you paste it): ")
            user_input_api_key = typed.replace(CTRL_V, "").strip()

            if CTRL_V in typed and not user_input_api_key:
                print(
                    "  Ctrl+V does not paste here. Right-click to paste the key, "
                    "or use your terminal's paste shortcut."
                )
                continue

            extracted_base_url = _extract_base_url_from_api_key(user_input_api_key)
            if (
                extracted_base_url is None
                and self.self_hosted_comet
                and not self._url_already_asked
            ):
                self._ask_for_url()

            current_iteration_url = extracted_base_url or self.base_url

            if opik_rest_helpers.is_api_key_correct(
                user_input_api_key,
                url=current_iteration_url,
            ):
                self.api_key = user_input_api_key
                # A gap before the workspace question.
                print()
                return
            else:
                # Printed like the prompt it answers, not logged.
                print(
                    f"  That API key is not valid on {current_iteration_url}. "
                    "Please try again."
                )
                # The address may be the wrong one of the two.
                self._url_already_asked = False
                retries -= 1
        raise ConfigurationError("API key is incorrect.")

    def _set_workspace(self) -> bool:
        """
        Determines and set the correct workspace based on current configuration, force flag, and user input.

        Returns:
            bool: a boolean indicating whether the configuration file needs updating.

        Raises:
            ConfigurationError: If the provided workspace is invalid.
        """

        # Case 1: Workspace was provided by the user and is valid
        if self.workspace is not None:
            if not opik_rest_helpers.is_workspace_name_correct(
                api_key=self.api_key, workspace=self.workspace, url=self.base_url
            ):
                raise ConfigurationError(
                    f"Workspace `{self.workspace}` is incorrect for the given API key."
                )
            return True if self.force else False

        # Case 2: Use workspace from the current configuration if not forced to change
        if (
            "workspace" in self.current_config.model_fields_set
            and self.current_config.workspace != config.OPIK_WORKSPACE_DEFAULT_NAME
            and not self.force
        ):
            self.workspace = self.current_config.workspace
            return False

        # Case 3: No workspace provided, prompt the user
        default_workspace = self._get_default_workspace()
        use_default_workspace = (
            True
            if self.automatic_approvals
            else ask_user_for_approval(f'Use the "{default_workspace}" workspace?')
        )

        if use_default_workspace:
            self.workspace = default_workspace
        else:
            self._ask_for_workspace()

        return True

    def _get_default_workspace(self) -> str:
        """
        Retrieves the default Opik workspace name associated with the given API key.

        Returns:
            str: The default workspace name.

        Raises:
            ConnectionError: If there's an error while fetching the default workspace.
        """
        if not self.api_key:
            raise ConfigurationError("API key must be set.")

        try:
            with httpx.Client() as client:
                client.headers.update({"Authorization": f"{self.api_key}"})
                response = client.get(
                    url=url_helpers.get_account_details_url(self.base_url)
                )

            if response.status_code != 200:
                raise ConnectionError(
                    f"Error while getting default workspace name: {response.text}"
                )

            default_workspace_name = response.json().get("defaultWorkspaceName")
            if not default_workspace_name:
                raise ConnectionError("defaultWorkspaceName not found in the response.")

            return default_workspace_name

        except httpx.RequestError as e:
            raise ConnectionError(f"Network error occurred: {str(e)}")
        except Exception as e:
            raise ConnectionError(f"Unexpected error occurred: {str(e)}")

    def _ask_for_workspace(self) -> None:
        """
        Prompt the user for an Opik instance workspace name and verify its validity.
        The function retries up to 3 times if the workspace name is invalid.

        Raises:
            ConfigurationError: Raised if the workspace name is invalid after 3 attempts.
        """
        retries = 3

        if not self.api_key:
            raise ConfigurationError("API key must be set to check workspace name.")

        if not is_interactive():
            raise ConfigurationError(
                "Workspace name missing - Please set your workspace name using the environment variable OPIK_WORKSPACE or provide it as an argument. For more details, refer to the documentation: https://www.comet.com/docs/opik/tracing/advanced/sdk_configuration."
            )

        while retries > 0:
            user_input_workspace = input("  Workspace name: ")
            if opik_rest_helpers.is_workspace_name_correct(
                api_key=self.api_key, workspace=user_input_workspace, url=self.base_url
            ):
                self.workspace = user_input_workspace
                return
            else:
                LOGGER.error(
                    "This workspace does not exist, please enter a workspace that you have access to."
                )
                retries -= 1
        raise ConfigurationError(
            "User does not have access to the workspaces provided."
        )

    def _set_project_name(self) -> bool:
        """
        Determines and sets the project name based on the current configuration or user input.

        This function handles three scenarios for setting the project name:
        1. If the project name is provided by the user and is valid.
        2. If no project name is provided, but a name exists in the current
           configuration and a force flag is not set.
        3. If no project name exists, prompts the user or uses a default project name
           based on approvals.

        Returns:
            bool: Indicates whether a new project name was explicitly set or not.
        """
        if self.connection_only:
            # Where this SDK logs traces; not part of which Opik to connect to.
            return False

        # Case 1: Project name was provided by the user and is valid
        if self.project_name is not None:
            return True if self.force else False

        # Case 2: Use project name from the current configuration if not forced to change
        if (
            "project_name" in self.current_config.model_fields_set
            and self.current_config.project_name != config.OPIK_PROJECT_DEFAULT_NAME
            and not self.force
        ):
            self.project_name = self.current_config.project_name
            return False

        # Case 3: No project name is provided, prompt the user
        default_project_name = self._get_suggested_project_name()
        use_default_project_name = (
            True
            if self.automatic_approvals
            else ask_user_for_approval(
                f'Use "{default_project_name}" as the project name?'
            )
        )

        if use_default_project_name:
            self.project_name = default_project_name
        else:
            self._ask_for_project_name()

        return True

    def _get_suggested_project_name(self) -> str:
        """
        Returns the best project name to suggest during configuration.
        Tries to fetch the most recently created project from the API,
        falling back to the hardcoded default if the API call fails.
        """
        recent_project = opik_rest_helpers.get_most_recent_project_name(
            api_key=self.api_key,
            workspace=self.workspace,
            api_url=self.api_url,
        )
        return recent_project or config.OPIK_PROJECT_DEFAULT_NAME

    @property
    def api_url(self) -> str:
        if not self.use_local:
            return urllib.parse.urljoin(self.base_url, "opik/api/")
        else:
            return urllib.parse.urljoin(self.base_url, "/api/")

    def _ask_for_project_name(self) -> None:
        user_input_project_name = input("  Project name: ")
        if user_input_project_name == "":
            raise ConfigurationError(
                "The project name cannot be empty. Please enter a valid project name. For more details, refer to the documentation: https://www.comet.com/docs/opik/tracing/advanced/sdk_configuration."
            )
        self.project_name = user_input_project_name

    def _update_config(self, save_to_file: bool) -> None:
        """
        Save changes to the config file and update the current session configuration.

        Raises:
            ConfigurationError: Raised if there is an issue saving the configuration or updating the session.
        """
        if self.connection_only:
            return

        try:
            url = self.api_url

            if save_to_file:
                new_config = opik.config.OpikConfig(
                    api_key=self.api_key,
                    url_override=url,
                    workspace=self.workspace
                    if self.workspace
                    else config.OPIK_WORKSPACE_DEFAULT_NAME,
                    project_name=self.project_name
                    if self.project_name
                    else config.OPIK_PROJECT_DEFAULT_NAME,
                )
                new_config.save_to_file()
                self._saved = True
                if self._report_configured is None:
                    LOGGER.info(
                        "Configuration saved to file: %s",
                        new_config.config_file_fullpath,
                    )

            # Update current session configuration
            opik.config.update_session_config("api_key", self.api_key)

            opik.config.update_session_config("url_override", url)
            opik.config.update_session_config("workspace", self.workspace)
            opik.config.update_session_config("project_name", self.project_name)
        except Exception as e:
            LOGGER.error(f"Failed to update config: {str(e)}")
            raise ConfigurationError("Failed to update configuration.")

    def _log_project_configuration_message(self) -> None:
        """
        Say where traces will go, now that the configuration is settled.
        """
        if self.connection_only:
            return

        if self._report_configured is not None:
            self._report_configured(
                Configured(
                    saved=self._saved,
                    config_file=str(self.current_config.config_file_fullpath),
                    url=None if self.base_url == OPIK_BASE_URL_CLOUD else self.base_url,
                    workspace=self.workspace or config.OPIK_WORKSPACE_DEFAULT_NAME,
                    project_name=self.project_name or config.OPIK_PROJECT_DEFAULT_NAME,
                )
            )
            return

        self._announce(
            f"Configuration completed successfully. Traces will be logged to "
            f"'{self.project_name}' project. To change the destination project, see: "
            f"{PROJECT_NAME_DOCS_URL}"
        )

    def _ask_for_url(self) -> None:
        """
        Prompt the user for an Opik instance URL and check if it is accessible.
        The function retries up to 3 times if the URL is not accessible.

        Raises:
            ConfigurationError: Raised if the URL provided by the user is not accessible after 3 attempts.
        """
        retries = 3
        while retries > 0:
            user_input_opik_url = input("  Opik instance URL: ")

            if user_input_opik_url == "":
                raise ConfigurationError(
                    "URL cannot be empty. Please enter a valid URL. For more details, refer to the documentation: https://www.comet.com/docs/opik/tracing/advanced/sdk_configuration."
                )

            user_input_opik_url = url_helpers.get_base_url(user_input_opik_url)

            # A Comet platform serves Opik under /opik/; at its root is the web
            # app, which answers no health check.
            opik_url = (
                urllib.parse.urljoin(user_input_opik_url, "opik/")
                if self.self_hosted_comet
                else user_input_opik_url
            )
            if opik_rest_helpers.is_instance_active(opik_url):
                self.base_url = user_input_opik_url
                return
            else:
                example_url = (
                    "https://comet.example.com/"
                    if self.self_hosted_comet
                    else OPIK_BASE_URL_LOCAL
                )
                LOGGER.error(
                    f"Opik is not accessible at {user_input_opik_url}. "
                    f"Please try again, the URL should follow a format similar to {example_url}"
                )
                retries -= 1
        raise ConfigurationError(
            "Cannot use the URL provided by the user. Opik instance is not active or not found."
        )

    def _try_set_url_from_api_key(self) -> None:
        assert self.api_key is not None
        extracted_base_url = _extract_base_url_from_api_key(self.api_key)

        if extracted_base_url is None:
            return

        normalized_extracted = url_helpers.get_base_url(extracted_base_url)
        if (
            normalized_extracted != url_helpers.get_base_url(self.base_url)
            and self.base_url != OPIK_BASE_URL_CLOUD
        ):
            LOGGER.warning(
                "The url provided in the configure (%s) method doesn't match the domain linked to the API key provided and will be ignored",
                self.base_url,
            )

        self.base_url = normalized_extracted


def _set_environment_variables_for_integrations(
    api_key: Optional[str], workspace: Optional[str], project_name: Optional[str]
) -> None:
    """
    Environment variables are set for use by some integrations (liteLLM, etc.) when both the API key, workspace
    name, and project name are provided by the user. According to the current implementation logic, these values will not be
    saved to the OPIK configuration file. As a result, some third-party integrations will not be able to use them.
    This is a workaround for this issue: https://github.com/comet-ml/opik/issues/2118
    """
    if api_key is not None:
        os.environ["OPIK_API_KEY"] = api_key
    if workspace is not None:
        os.environ["OPIK_WORKSPACE"] = workspace
    if project_name is not None:
        os.environ["OPIK_PROJECT_NAME"] = project_name


def _extract_base_url_from_api_key(api_key: str) -> Optional[str]:
    opik_api_key_ = opik_api_key.parse_api_key(api_key)

    if opik_api_key_ is not None and opik_api_key_.base_url is not None:
        return opik_api_key_.base_url

    return None


def configure(
    api_key: Optional[str] = None,
    workspace: Optional[str] = None,
    url: Optional[str] = None,
    use_local: bool = False,
    force: bool = False,
    automatic_approvals: Optional[bool] = None,
    url_override: Optional[str] = None,
    project_name: Optional[str] = None,
) -> None:
    """
    Create a local configuration file for the Python SDK. If a configuration file already exists,
    it will not be overwritten unless the `force` parameter is set to True.

    Args:
        api_key: The API key if using an Opik Cloud.
        workspace: The workspace name if using an Opik Cloud.
        url: The URL of the Opik instance if you are using a local deployment. [Deprecated: use `url_override` instead]
        url_override: The URL of the Opik instance if you are using a local deployment.
        use_local: Whether to use a local deployment.
        force: If true, the configuration file will be recreated and existing settings
               will be overwritten with passed parameters. Furthermore, all settings will be auto-accepted
               without user confirmation if `automatic_approvals` is not set to `False`.
        automatic_approvals: if True, `yes` will automatically be answered whenever a user approval is required
        project_name: The name of the project to configure. If not provided, the default project will be used.

    Raises:
        ConfigurationError
    """
    if url is not None:
        LOGGER.warning(
            "The `url` parameter is deprecated. Please use `url_override` instead."
        )
        if url_override is None:
            url_override = url

    client = OpikConfigurator(
        api_key=api_key,
        workspace=workspace,
        url=url_override,
        use_local=use_local,
        force=force,
        automatic_approvals=automatic_approvals
        if automatic_approvals is not None
        else force,
        project_name=project_name,
    )
    client.configure()
