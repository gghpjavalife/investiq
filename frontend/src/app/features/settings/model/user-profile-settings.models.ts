export interface UserProfileSettings {
  readonly name: string;
  readonly email: string;
  readonly phoneCountry: string;
  readonly phoneNationalNumber: string;
}

export interface UserProfileSettingsResponse extends UserProfileSettings {
  readonly credentialStorageAvailable: boolean;
  readonly stored: boolean;
}

export interface UserProfileSettingsStatus {
  readonly credentialStorageAvailable: boolean;
  readonly stored: boolean;
}

export const DEFAULT_USER_PROFILE_SETTINGS: UserProfileSettings = {
  name: '',
  email: '',
  phoneCountry: 'India',
  phoneNationalNumber: ''
};
