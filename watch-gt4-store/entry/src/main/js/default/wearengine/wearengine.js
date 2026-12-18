/**
 * Huawei Wear Engine Lite Wearable P2P Client Wrapper
 *
 * Based on Huawei's official Lite Wearable Wear Engine JS SDK specification:
 *   - Device: Huawei Watch GT 4 (HarmonyOS Lite Wearable / JerryScript ES5)
 *   - Communication: Bluetooth P2P messaging with paired Android companion app
 *   - Native Binding: '@system.wearengine' (featureAbility before SDK 401)
 *
 * Refactored for JerryScript compatibility:
 *   - Uses ES5 function constructors and prototypes (no ES6 class / static getters)
 *   - Exports { P2pClient, Message, Builder, getP2pClient } at top level
 *   - Extracts payload cleanly across string, data, builder, and description forms
 *   - Tracks wrapper on registerReceiver for clean unregisterReceiver forwarding
 *   - Safe for test / simulation environments without native bindings
 *
 * Ready for drop-in replacement if DevEco imports Huawei's official SDK .js bundle.
 */

/* global FeatureAbility */

var nativeWear = null;
try {
  if (typeof require !== 'undefined') {
    try {
      nativeWear = require('@system.wearengine');
    } catch (_e) {
      nativeWear = null;
    }
  }
} catch (_ignored) {
  nativeWear = null;
}

function parseWearEngineVersion(data) {
  var value = data;
  if (value && typeof value === 'object') {
    if (value.version !== undefined && value.version !== null) {
      value = value.version;
    } else if (value.sdkVersion !== undefined && value.sdkVersion !== null) {
      value = value.sdkVersion;
    } else if (value.result !== undefined && value.result !== null) {
      value = value.result;
    }
  }
  if (value === null || value === undefined) {
    return 0;
  }
  var parts = String(value).split('.');
  var parsed = parseInt(parts[parts.length - 1], 10);
  return isNaN(parsed) ? 0 : parsed;
}

function getFeatureAbility() {
  if (typeof FeatureAbility !== 'undefined' && FeatureAbility) {
    return FeatureAbility;
  }
  return null;
}

function pickApi(version, methodName) {
  if (!nativeWear) {
    return null;
  }
  var hasWear = typeof nativeWear[methodName] === 'function';
  var featureAbility = getFeatureAbility();
  var hasFa = Boolean(featureAbility && typeof featureAbility[methodName] === 'function');
  if (version >= 401) {
    if (hasWear) {
      return nativeWear;
    }
    if (hasFa) {
      return featureAbility;
    }
    return null;
  }
  if (version > 0 && version < 401) {
    if (hasFa) {
      return featureAbility;
    }
    if (hasWear) {
      return nativeWear;
    }
    return null;
  }
  if (version === 0) {
    if (hasWear) {
      return nativeWear;
    }
    if (hasFa) {
      return featureAbility;
    }
    return null;
  }
  return null;
}

/**
 * Message Builder for Lite Wearable P2P messages.
 * @constructor
 */
export function Builder() {
  this.data = null;
  this.description = '';
  this.payload = null;
  this.type = 0;
}

Builder.prototype.setData = function(data) {
  this.data = data;
  return this;
};

Builder.prototype.setDescription = function(description) {
  this.description = description;
  return this;
};

Builder.prototype.setPayload = function(payload) {
  this.payload = payload;
  return this;
};

Builder.prototype.setType = function(type) {
  this.type = type;
  return this;
};

Builder.prototype.build = function() {
  return new Message(this);
};

/**
 * Message object transferred between Watch and Phone.
 * @constructor
 * @param {Builder} [builder]
 */
export function Message(builder) {
  this.data = builder ? builder.data : null;
  this.description = builder ? builder.description : '';
  this.payload = builder ? builder.payload : null;
  this.type = builder ? builder.type : 0;
  this.builder = builder || null;
}

Message.Builder = Builder;

/**
 * Extracts payload string or buffer from diverse SDK caller conventions.
 * @param {*} message
 * @returns {string|*}
 */
function extractPayload(message) {
  if (typeof message === 'string') {
    return message;
  }
  if (!message || typeof message !== 'object') {
    return '';
  }
  if (message.data !== null && message.data !== undefined) {
    return message.data;
  }
  if (message.builder && typeof message.builder === 'object') {
    if (message.builder.data !== null && message.builder.data !== undefined) {
      return message.builder.data;
    }
    if (message.builder.description) {
      return message.builder.description;
    }
    if (message.builder.payload !== null && message.builder.payload !== undefined) {
      return message.builder.payload;
    }
  }
  if (message.description) {
    return message.description;
  }
  if (message.payload !== null && message.payload !== undefined) {
    return message.payload;
  }
  return '';
}

/**
 * P2pClient wrapper for Lite Wearable applications.
 * @constructor
 */
export function P2pClient() {
  this.peerPkgName = '';
  this.peerFingerPrint = '';
  this.receiver = null;
  this.isRegistered = false;
  this._nativeReceiverWrapper = null;
  this._receiverApi = null;
  this.version = 0;

  var self = this;
  if (nativeWear && typeof nativeWear.getWearEngineVersion === 'function') {
    try {
      nativeWear.getWearEngineVersion({
        sdkVersion: '3',
        complete: function(data) {
          self.version = parseWearEngineVersion(data);
        },
        fail: function() {}
      });
    } catch (_err) {
      self.version = 0;
    }
  }
}

/**
 * Sets the package name of the target Android companion app.
 * @param {string} pkgName - e.g., 'com.bydopenremote.app'
 */
P2pClient.prototype.setPeerPkgName = function(pkgName) {
  this.peerPkgName = pkgName || '';
  if (nativeWear && typeof nativeWear.setPackageName === 'function') {
    var appName = this.peerPkgName;
    try {
      nativeWear.setPackageName({
        appName: appName,
        complete: function() {},
        fail: function(err) {
          console.warn('nativeWear.setPackageName failed:', err);
        }
      });
    } catch (err) {
      console.warn('nativeWear.setPackageName failed:', err);
    }
  }
};

/**
 * Sets the SHA-256 certificate fingerprint of the target Android app.
 * Automatically removes all colons (':') for DevEco / Wear Engine compliance.
 * @param {string} fingerPrint
 */
P2pClient.prototype.setPeerFingerPrint = function(fingerPrint) {
  this.peerFingerPrint = fingerPrint ? String(fingerPrint).split(':').join('') : '';
  if (nativeWear && typeof nativeWear.setFingerprint === 'function') {
    var appName = this.peerPkgName;
    var appCert = this.peerFingerPrint;
    try {
      nativeWear.setFingerprint({
        appName: appName,
        appCert: appCert,
        complete: function() {},
        fail: function(err) {
          console.warn('nativeWear.setFingerprint failed:', err);
        }
      });
    } catch (err) {
      console.warn('nativeWear.setFingerprint failed:', err);
    }
  }
};

/**
 * Registers a receiver callback to receive messages from the paired phone.
 * @param {object} receiver - Object with onSuccess, onFailure, and onReceiveMessage callbacks
 */
P2pClient.prototype.registerReceiver = function(receiver) {
  this.receiver = receiver;
  this.isRegistered = true;

  if (nativeWear) {
    var api = pickApi(this.version, 'subscribeMsg');
    if (!api) {
      this.isRegistered = false;
      this._receiverApi = null;
      if (receiver && typeof receiver.onFailure === 'function') {
        receiver.onFailure(-1, 'subscribeMsg unavailable');
      }
      return;
    }
    this._receiverApi = api;
    try {
      api.subscribeMsg({
        success: function(data) {
          if (!data) {
            if (receiver && typeof receiver.onSuccess === 'function') {
              receiver.onSuccess();
            }
            return;
          }
          if (data.isRegister) {
            if (receiver && typeof receiver.onSuccess === 'function') {
              receiver.onSuccess();
            }
            return;
          }
          if (data.isFileType) {
            if (receiver && typeof receiver.onReceiveMessage === 'function') {
              receiver.onReceiveMessage({ isFileType: true, name: data.file });
            }
            return;
          }
          if (data.message !== undefined && data.message !== null) {
            if (receiver && typeof receiver.onReceiveMessage === 'function') {
              receiver.onReceiveMessage(data.message);
            }
          }
        },
        fail: function(errCode, errDesc) {
          if (receiver && typeof receiver.onFailure === 'function') {
            receiver.onFailure(errCode, errDesc);
          }
        }
      });
      return;
    } catch (err) {
      console.warn('nativeWear.subscribeMsg failed:', err);
      this.isRegistered = false;
      this.receiver = null;
      this._receiverApi = null;
      if (receiver && typeof receiver.onFailure === 'function') {
        receiver.onFailure(-1, String(err && err.message ? err.message : err));
      }
      return;
    }
  }

  if (receiver && typeof receiver.onSuccess === 'function') {
    receiver.onSuccess({ code: 0, msg: 'Receiver registered (simulation)' });
  }
};

/**
 * Unregisters the currently active receiver.
 * @param {object} [receiver] - Optional specific receiver reference
 */
P2pClient.prototype.unregisterReceiver = function(receiver) {
  var activeReceiver = receiver || this.receiver;
  var api = pickApi(this.version, 'unsubscribeMsg');
  this.receiver = null;
  this.isRegistered = false;
  this._nativeReceiverWrapper = null;
  this._receiverApi = null;

  if (!nativeWear) {
    return;
  }
  if (!api) {
    if (activeReceiver && typeof activeReceiver.onFailure === 'function') {
      activeReceiver.onFailure(-1, 'unsubscribeMsg unavailable');
    }
    return;
  }
  try {
    api.unsubscribeMsg();
  } catch (err) {
    console.warn('nativeWear.unsubscribeMsg failed:', err);
  }
};

/**
 * Sends a message to the paired Android companion app.
 * @param {Message|Builder|string|object} message
 * @param {object} [callback] - Callback object with onSuccess, onFailure, and onSendResult
 */
P2pClient.prototype.send = function(message, callback) {
  var payload = extractPayload(message);

  if (nativeWear) {
    var api = pickApi(this.version, 'sendMsg');
    if (!api) {
      if (callback && typeof callback.onFailure === 'function') {
        callback.onFailure(-1, 'sendMsg unavailable');
      }
      return;
    }
    try {
      api.sendMsg({
        deviceId: 'remote',
        bundleName: this.peerPkgName,
        abilityName: '',
        message: payload,
        success: function(data) {
          if (callback && typeof callback.onSuccess === 'function') {
            callback.onSuccess(data);
          }
          if (callback && typeof callback.onSendResult === 'function') {
            callback.onSendResult(0);
          }
        },
        fail: function(errCode, errDesc) {
          if (callback && typeof callback.onFailure === 'function') {
            callback.onFailure(errCode, errDesc);
          }
        }
      });
    } catch (err) {
      console.warn('nativeWear.sendMsg failed:', err);
      if (callback && typeof callback.onFailure === 'function') {
        callback.onFailure(-1, String(err && err.message ? err.message : err));
      }
    }
    return;
  }

  // Fallback for simulation / tests
  if (callback && typeof callback.onSuccess === 'function') {
    callback.onSuccess({ code: 0, msg: 'Message sent (simulation)' });
  }
};

/**
 * Pings the paired phone to test connection status.
 * @param {object} [callback] - Callback object with onSuccess and onFailure
 */
P2pClient.prototype.ping = function(callback) {
  if (nativeWear) {
    var api = pickApi(this.version, 'detect');
    if (!api) {
      if (callback && typeof callback.onFailure === 'function') {
        callback.onFailure(-1, 'detect unavailable');
      }
      return;
    }
    try {
      api.detect({
        bundleName: this.peerPkgName,
        success: function(data) {
          if (callback && typeof callback.onSuccess === 'function') {
            callback.onSuccess(data);
          }
        },
        fail: function(errCode, errDesc) {
          if (callback && typeof callback.onFailure === 'function') {
            callback.onFailure(errCode, errDesc);
          }
        }
      });
    } catch (err) {
      console.warn('nativeWear.detect failed:', err);
      if (callback && typeof callback.onFailure === 'function') {
        callback.onFailure(-1, String(err && err.message ? err.message : err));
      }
    }
    return;
  }

  if (callback && typeof callback.onSuccess === 'function') {
    callback.onSuccess({ code: 0, msg: 'Ping success (simulation)' });
  }
};

/**
 * Convenience factory to create a P2pClient instance.
 * @returns {P2pClient}
 */
export function getP2pClient() {
  return new P2pClient();
}

export default {
  Message: Message,
  Builder: Builder,
  P2pClient: P2pClient,
  getP2pClient: getP2pClient
};
