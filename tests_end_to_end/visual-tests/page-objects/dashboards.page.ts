import { Page } from '@playwright/test';
import { BasePage } from './base.page';

export class DashboardsPage extends BasePage {
  constructor(page: Page, baseUrl: string, workspace: string) {
    super(page, baseUrl, workspace);
  }

  async goto(projectId: string): Promise<void> {
    await this.page.goto(this.url(`projects/${projectId}/dashboards`));
    await this.page.waitForLoadState('load');
    await this.dismissWelcomeDialogIfPresent();
  }

  async waitForLoaded(): Promise<void> {
    await this.page
      .getByRole('row')
      .filter({ has: this.page.getByRole('cell', { name: 'Project overview', exact: true }) })
      .waitFor({ state: 'visible', timeout: 20000 });
  }
}
