/* This file is part of the Android Clementine Remote.
 * Copyright (C) 2013, Andreas Muttscheller <asfa194@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/

package de.qspool.clementineremote.ui;

import android.os.Handler;
import android.os.Looper;
import android.os.Message;

import java.lang.ref.WeakReference;

import de.qspool.clementineremote.R;
import de.qspool.clementineremote.backend.elements.ServiceFound;
import de.qspool.clementineremote.backend.pb.ClementineMessage;

/**
 * This class is used to handle the messages sent from the
 * connection thread
 */
public class ConnectActivityHandler extends Handler {

    WeakReference<ConnectActivity> mDialog;

    ConnectActivityHandler(ConnectActivity connectActivity) {
        super(Looper.getMainLooper());
        mDialog = new WeakReference<>(connectActivity);
    }

    @Override
    public void handleMessage(Message msg) {
        ConnectActivity cd = mDialog.get();
        if (cd != null) {
            if (msg.obj instanceof ClementineMessage) {
                ClementineMessage clementineMessage = (ClementineMessage) msg.obj;

                if (clementineMessage.isErrorMessage()) {
                    // We have got an error
                    switch (clementineMessage.getErrorMessage()) {
                        case NO_CONNECTION:
                            cd.connectionEnded();
                            cd.noConnection();
                            break;
                        case OLD_PROTO:
                            cd.connectionEnded();
                            cd.oldProtoVersion();
                            break;
                        case IDENTITY_CHANGED:
                            cd.connectionEnded();
                            cd.identityChanged();
                            break;
                        default:
                            cd.connectionEnded();
                            cd.noConnection();
                            break;
                    }
                    cd.disconnected(clementineMessage);
                } else {
                    // Okay, normal message
                    switch (clementineMessage.getMessageType()) {
                        case INFO:
                            cd.showProgress(R.string.connectdialog_download_data);
                            break;
                        case FIRST_DATA_SENT_COMPLETE:
                            cd.connectionEnded();
                            cd.showPlayerDialog();
                            break;
                        case DISCONNECT:
                            cd.connectionEnded();
                            cd.disconnected(clementineMessage);
                            break;
                        default:
                            break;
                    }
                }
            } else if (msg.obj instanceof ServiceFound) {
                cd.serviceFound();
            }
        }
    }
}
