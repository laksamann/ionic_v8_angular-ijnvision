import { KioskLockdown } from '../../plugins/kiosk-lockdown.plugin';
import { AfterViewInit, Component, ElementRef, HostListener, QueryList, ViewChildren } from '@angular/core';
import { IonicModule } from '@ionic/angular';
import { Capacitor } from '@capacitor/core';
import { addIcons } from 'ionicons';
import { arrowForwardOutline, wifiOutline, sunnyOutline, moonOutline } from 'ionicons/icons';
import { AppStateService } from '../../services/app-state.service';
import { WifiSettings } from '../../plugins/wifi-settings.plugin';

@Component({
  selector: 'app-settings',
  standalone: true,
  imports: [IonicModule],
  templateUrl: './settings.page.html',
  styleUrl: './settings.page.scss',
})
export class SettingsPage implements AfterViewInit {
  @ViewChildren('focusRow') focusRows!: QueryList<ElementRef<HTMLElement>>;
  readonly wifiAvailable = Capacitor.getPlatform() === 'android';
  saving = false;
  message = '';

  constructor(public appState: AppStateService) {
    addIcons({ arrowForwardOutline, wifiOutline, sunnyOutline, moonOutline });
  }

  ngAfterViewInit(): void {
    setTimeout(() => this.focusRows.first?.nativeElement.focus(), 0);
  }

  @HostListener('window:keydown', ['$event'])
  onKeydown(event: KeyboardEvent): void {
    if (event.target instanceof HTMLInputElement || event.target instanceof HTMLTextAreaElement) return;
    const controls = this.focusRows?.toArray().map(row => row.nativeElement)
      .filter(control => !control.matches(':disabled')) ?? [];
    const direction = ['ArrowDown', 'ArrowRight'].includes(event.key) ? 1
      : ['ArrowUp', 'ArrowLeft'].includes(event.key) ? -1 : 0;
    if (!direction || !controls.length) return;
    event.preventDefault();
    const index = controls.indexOf(document.activeElement as HTMLElement);
    controls[Math.max(0, Math.min(controls.length - 1, index + direction))].focus();
  }

  async openWifiSettings(): Promise<void> {
    try {
      await WifiSettings.openSettings();
    } catch {
      this.message = 'Wi-Fi settings could not be opened on this device.';
    }
  }

  async setTheme(theme: 'light' | 'dark'): Promise<void> {
    if (this.saving) return;
    this.saving = true;
    this.message = '';
    try {
      await this.appState.updateConfigFromDevice({ contentTheme: theme });
      this.message = 'Theme saved. Return to the display to see your content.';
    } catch {
      this.message = 'Could not save the theme. Check your connection and try again.';
    } finally {
      this.saving = false;
    }
  }

  async emergencyUnlock(): Promise<void> {
    if (this.saving) return;
    this.saving = true;
    try {
      const result = await KioskLockdown.requestEmergencyUnlock();
      this.message = result.message;
    } catch { this.message = 'Emergency unlock unavailable. Install the updated APK or use ADB recovery.'; }
    finally { this.saving = false; }
  }

  close(): void {
    this.appState.closeSettings();
  }
}
